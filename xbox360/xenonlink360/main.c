#include <xbox360/xboxkrnl.h>
#include <xbox360/xam/net.h>

#define RELAY_PORT 36000
#define CALLER XNCALLER_SYSAPP

/* Native MEC capture ABI.
 * Continuous, single-producer/single-consumer audio relay.
 * The MEC client stays registered until a full console power-off.
 */
#define RING_BLOCKS 64u
#define RING_MASK (RING_BLOCKS - 1u)
#define FRAMES_PER_BLOCK 256u
#define PCM_BLOCK_BYTES (FRAMES_PER_BLOCK * 4u)
#define QUEUE_HIGH 12u    // 64 ms of queued capture
#define QUEUE_TARGET 4u   // 21.3 ms retained after trimming
#define QUEUE_START 4u    // prefill after startup or underrun
#define MAX_LATE_100NS 300000LL // rebase after a 30 ms scheduling stall
#define BLOCK_100NS 53333LL // 256 frames at 48 kHz
#define TRACE_ROWS 64u
#define TRACE_GAP_100NS 300000LL
/* All diagnostics are written only by RelayThread. Read them after a session
 * using a new connection beginning with '?'. No periodic debug printing. */
static unsigned int diag[16] = {0x41523132u}; /* AR12 */
static unsigned int trace[TRACE_ROWS][7];

static BOOL SendBytes(SOCKET client, const void *buffer, INT bytes)
{
    const char *p = (const char *)buffer;
    INT done = 0;
    while (done < bytes) {
        INT n = NetDll_send(CALLER, client, p + done, bytes - done, 0);
        if (n <= 0) return FALSE;
        done += n;
    }
    return TRUE;
}

/* Existing receive-only clients need not send anything. A new client may
 * send '?' for the last session's diagnostics or 'T' for paced test silence. */
static char ClientMode(SOCKET client)
{
    fd_set fds = {0};
    struct timeval timeout = {0};
    char mode = 0;
    fds.fd_count = 1;
    fds.fd_array[0] = client;
    timeout.tv_usec = 250000;
    if (NetDll_select(CALLER, 0, &fds, NULL, NULL, &timeout) > 0) {
        if (NetDll_recv(CALLER, client, &mode, 1, 0) != 1)
            mode = 0;
    }
    return mode;
}

typedef struct {
    VOID (*callback)(PVOID);
    PVOID context;
} MEC_CLIENT;

typedef LONG (*MEC_REGISTER)(MEC_CLIENT *, PVOID *);
typedef LONG (*MEC_CAPTURE)(PVOID, FLOAT *);

static MEC_CLIENT mec_client;
static MEC_CAPTURE mec_capture;
static PVOID mec_handle;
/* Only the capture callback advances write_block; only RelayThread
 * advances read_block. Never overwrite a slot until the consumer releases it.
 * Unsigned subtraction handles counter wrap with a bounded outstanding count.
 */
static unsigned int write_block;
static unsigned int read_block;
static unsigned int session_active;
static unsigned int dropped_blocks;
static unsigned int callback_count;
static unsigned int capture_failures;
static unsigned int captured_blocks;
static unsigned int last_capture_status;
static const unsigned char silence[PCM_BLOCK_BYTES] = {0};

/* Only the serialized callback writes these counters. */
static VOID CountEvent(unsigned int *counter)
{
    unsigned int n = __atomic_load_n(counter, __ATOMIC_RELAXED);
    __atomic_store_n(counter, n + 1u, __ATOMIC_RELAXED);
}
static unsigned int attempted;
static unsigned int registration_ok;
static FLOAT capture_frame[6 * FRAMES_PER_BLOCK]
    __attribute__((aligned(128)));
static unsigned char ring[RING_BLOCKS][PCM_BLOCK_BYTES];

static unsigned short ToPCM16(FLOAT sample)
{
    // Also reject NaN before conversion.
    if (!(sample >= -1.0f))
        sample = sample < -1.0f ? -1.0f : 0.0f;
    if (sample > 1.0f)
        sample = 1.0f;
    return (unsigned short)(int)(sample * 32767.0f);
}

static VOID CaptureCallback(PVOID context)
{
    (void)context;
    PVOID handle = __atomic_load_n(&mec_handle, __ATOMIC_ACQUIRE);
    if (!handle)
        return;

    // Continue draining the native capture client even without a TCP peer.
    // As in v008, this assumes serialized callbacks for the MEC client.
    CountEvent(&callback_count);
    LONG status = mec_capture(handle, capture_frame);
    __atomic_store_n(&last_capture_status, (unsigned int)status, __ATOMIC_RELAXED);
    if (status < 0)
    {
        CountEvent(&capture_failures);
        return;
    }
    CountEvent(&captured_blocks);

    if (!__atomic_load_n(&session_active, __ATOMIC_ACQUIRE))
        return;

    unsigned int head = __atomic_load_n(&write_block, __ATOMIC_RELAXED);
    unsigned int tail = __atomic_load_n(&read_block, __ATOMIC_ACQUIRE);
    if (head - tail >= RING_BLOCKS)
    {
        // Single writer: no atomic read-modify-write instructions needed.
        unsigned int dropped = __atomic_load_n(&dropped_blocks, __ATOMIC_RELAXED);
        __atomic_store_n(&dropped_blocks, dropped + 1u, __ATOMIC_RELEASE);
        return;
    }

    unsigned char *out = ring[head & RING_MASK];
    for (unsigned int i = 0; i < FRAMES_PER_BLOCK; ++i)
    {
        /* Six planar channels: FL, FR, FC, LFE, BL, BR.
         * Fold the center and surround channels into stereo, with modest
         * LFE contribution and headroom before the existing PCM clamp. */
        FLOAT fl = capture_frame[i];
        FLOAT fr = capture_frame[FRAMES_PER_BLOCK + i];
        FLOAT fc = capture_frame[2u * FRAMES_PER_BLOCK + i];
        FLOAT lfe = capture_frame[3u * FRAMES_PER_BLOCK + i];
        FLOAT bl = capture_frame[4u * FRAMES_PER_BLOCK + i];
        FLOAT br = capture_frame[5u * FRAMES_PER_BLOCK + i];
        FLOAT common = 0.70710678f * fc + 0.25f * lfe;
        unsigned short l = ToPCM16(0.5f * (fl + common + 0.70710678f * bl));
        unsigned short r = ToPCM16(0.5f * (fr + common + 0.70710678f * br));
        out[4*i] = (unsigned char)l;
        out[4*i+1] = (unsigned char)(l >> 8);
        out[4*i+2] = (unsigned char)r;
        out[4*i+3] = (unsigned char)(r >> 8);
    }
    __atomic_store_n(&write_block, head + 1u, __ATOMIC_RELEASE);
}

static BOOL StartCapture(void)
{
    PLDR_DATA_TABLE_ENTRY kernel = NULL;
    PVOID reg = NULL, capture = NULL, unregister = NULL, handle = NULL;

    // At most one registration attempt per boot. Do not guess the unregister ABI.
    if (attempted)
        return registration_ok ? TRUE : FALSE;
    attempted = 1;

    if (XexGetModuleHandle("xboxkrnl.exe", &kernel) < 0 || !kernel ||
        XexGetProcedureAddress(kernel, 800, &reg) < 0 || !reg ||
        XexGetProcedureAddress(kernel, 801, &unregister) < 0 || !unregister ||
        XexGetProcedureAddress(kernel, 802, &capture) < 0 || !capture)
        return FALSE;

    mec_capture = (MEC_CAPTURE)capture;
    mec_client.callback = CaptureCallback;
    mec_client.context = NULL;

    LONG status = ((MEC_REGISTER)reg)(&mec_client, &handle);
    DbgPrint("[AudioRelay] MEC register status: %08x\n", (unsigned int)status);
    if (status < 0 || !handle)
        return FALSE;

    __atomic_store_n(&mec_handle, handle, __ATOMIC_RELEASE);
    registration_ok = 1;
    return TRUE;
}

static VOID RelayThread(PVOID Context)
{
    (void)Context;

    WSADATA wsa = {0};
    SOCKADDR_IN addr = {0};

    SOCKET server = INVALID_SOCKET;
    SOCKET client = INVALID_SOCKET;

    DbgPrint("[AudioRelay] Worker started\n");

    if (NetDll_WSAStartup(CALLER, 0x0202, &wsa) != 0)
    {
        DbgPrint("[AudioRelay] WSAStartup failed\n");
        goto cleanup;
    }

    server = NetDll_socket(
        CALLER,
        AF_INET,
        SOCK_STREAM,
        IPPROTO_TCP
    );

    if (server == INVALID_SOCKET)
        goto cleanup;

    BOOL enabled = TRUE;

    if (NetDll_setsockopt(
        CALLER,
        server,
        SOL_SOCKET,
        0x5801,
        (PCSTR)&enabled,
        sizeof(enabled)) == SOCKET_ERROR)
    {
        DbgPrint("[AudioRelay] SO_INSECURE failed: %d\n",
            NetDll_WSAGetLastError(CALLER));

        goto cleanup;
    }

    DbgPrint("[AudioRelay] LAN socket configured\n");

    // Xbox 360 is already big-endian.
    addr.sin_family = AF_INET;
    addr.sin_port = RELAY_PORT;
    addr.sin_addr.s_addr = 0;

    if (NetDll_bind(
        CALLER,
        server,
        (const struct sockaddr *)&addr,
        sizeof(addr)) == SOCKET_ERROR)
    {
        goto cleanup;
    }

    if (NetDll_listen(CALLER, server, 1) == SOCKET_ERROR)
        goto cleanup;

    DbgPrint("[AudioRelay] Listening on port 36000\n");
    while (TRUE)
    {
        // Wait in five-minute intervals; remain available.
        fd_set readfds = {0};
        struct timeval timeout = {0};

        readfds.fd_count = 1;
        readfds.fd_array[0] = server;
        timeout.tv_sec = 300;

        INT ready = NetDll_select(
            CALLER, 0, &readfds, NULL, NULL, &timeout
        );

        if (ready == 0)
            continue;
        if (ready < 0)
        {
            DbgPrint("[AudioRelay] listen select failed: %d\n",
                NetDll_WSAGetLastError(CALLER));
            goto cleanup;
        }

        client = NetDll_accept(CALLER, server, NULL, NULL);

        if (client == INVALID_SOCKET)
        {
            DbgPrint("[AudioRelay] accept failed: %d\n",
                NetDll_WSAGetLastError(CALLER));
            goto cleanup;
        }

        DbgPrint("[AudioRelay] Client connected\n");

#ifdef SO_SNDBUF
        /* Best effort: limit additional queuing inside TCP. */
        INT sendBuffer = 8192;
        NetDll_setsockopt(CALLER, client, SOL_SOCKET, SO_SNDBUF,
            (PCSTR)&sendBuffer, sizeof(sendBuffer));
#endif

        INT sendTimeout = 5000;

        if (NetDll_setsockopt(
            CALLER,
            client,
            SOL_SOCKET,
            SO_SNDTIMEO,
            (PCSTR)&sendTimeout,
            sizeof(sendTimeout)) == SOCKET_ERROR)
        {
            goto session_cleanup;
        }

        BOOL noDelay = TRUE;
        NetDll_setsockopt(CALLER, client, IPPROTO_TCP, TCP_NODELAY,
            (PCSTR)&noDelay, sizeof(noDelay));

        char mode = ClientMode(client);
        if (mode == '?')
        {
            if (SendBytes(client, diag, sizeof(diag)))
                SendBytes(client, trace, sizeof(trace));
            NetDll_shutdown(CALLER, client, SD_SEND);
            goto session_cleanup;
        }
        BOOL test_silence = mode == 'T';
        if (!test_silence && !StartCapture())
        {
            // Do not send diagnostic text into a raw PCM stream.
            DbgPrint("[AudioRelay] MEC registration failed\n");
            goto session_cleanup;
        }

        // Discard queued samples from a previous session. Counters never reset.
        unsigned int head = __atomic_load_n(&write_block, __ATOMIC_ACQUIRE);
        __atomic_store_n(&read_block, head, __ATOMIC_RELEASE);
        __atomic_store_n(&session_active, test_silence ? 0u : 1u, __ATOMIC_RELEASE);

        LARGE_INTEGER pause, now;
        LONGLONG deadline;
        BOOL priming = TRUE;
        unsigned int trimmed = 0, silent_blocks = 0, sent_blocks = 0;
        unsigned int underruns = 0, rebases = 0;
        pause.QuadPart = -10000LL;
        DbgPrint("[AudioRelay] v012 streaming started\n");
        KeQuerySystemTime(&now);
        deadline = now.QuadPart;
        LONGLONG previous_time = now.QuadPart;
        LONGLONG start_time = now.QuadPart;
        unsigned int cb_start = __atomic_load_n(&callback_count, __ATOMIC_RELAXED);
        unsigned int ok_start = __atomic_load_n(&captured_blocks, __ATOMIC_RELAXED);
        unsigned int fail_start = __atomic_load_n(&capture_failures, __ATOMIC_RELAXED);
        unsigned int drop_start = __atomic_load_n(&dropped_blocks, __ATOMIC_RELAXED);
        unsigned int previous_cb = cb_start, previous_ok = ok_start;
        unsigned int previous_phase = 0;
        for (unsigned int j = 1; j < 16; ++j) diag[j] = 0;
        diag[1] = test_silence ? 1u : 0u;
        diag[2] = 1u; /* session exists */

        while (TRUE)
        {
            KeQuerySystemTime(&now);
            unsigned int tail = __atomic_load_n(&read_block, __ATOMIC_RELAXED);
            head = __atomic_load_n(&write_block, __ATOMIC_ACQUIRE);
            unsigned int queued = head - tail;
            unsigned int cb = __atomic_load_n(&callback_count, __ATOMIC_RELAXED);
            unsigned int ok = __atomic_load_n(&captured_blocks, __ATOMIC_RELAXED);
            LONGLONG gap = now.QuadPart - previous_time;
            if (gap >= TRACE_GAP_100NS || gap < 0)
            {
                unsigned int index = diag[3] & (TRACE_ROWS - 1u);
                unsigned int *row = trace[index];
                LONGLONG elapsed = now.QuadPart - start_time;
                row[0] = elapsed < 0 ? 0u : (unsigned int)(elapsed / 10000LL);
                row[1] = gap < 0 ? 0xffffffffu : (unsigned int)(gap / 10000LL);
                row[2] = previous_phase;
                row[3] = cb - previous_cb;
                row[4] = ok - previous_ok;
                row[5] = queued;
                row[6] = sent_blocks;
                ++diag[3];
            }
            previous_time = now.QuadPart;
            previous_cb = cb;
            previous_ok = ok;
            previous_phase = 0;
            diag[4] = cb - cb_start;
            diag[5] = ok - ok_start;
            diag[6] = __atomic_load_n(&capture_failures, __ATOMIC_RELAXED) - fail_start;
            diag[7] = __atomic_load_n(&dropped_blocks, __ATOMIC_RELAXED) - drop_start;
            diag[8] = trimmed;
            diag[9] = silent_blocks;
            diag[10] = sent_blocks;
            diag[11] = underruns;
            diag[12] = rebases;
            diag[13] = __atomic_load_n(&last_capture_status, __ATOMIC_RELAXED);
            if (queued > diag[15]) diag[15] = queued;

            /* One output block per nominal 5.333 ms slot, whether real
             * audio or silence. No independent silence clock to race the
             * returning capture producer. Rebase instead of sending a huge
             * catch-up burst after long stalls or wall-clock changes. */
            LONGLONG remaining = deadline - now.QuadPart;
            if (remaining < -MAX_LATE_100NS || remaining > MAX_LATE_100NS)
            {
                deadline = now.QuadPart;
                ++rebases;
                priming = TRUE;
                remaining = 0;
            }
            if (remaining > 0)
            {
                previous_phase = 1;
                KeDelayExecutionThread(KernelMode, FALSE, &pause);
                continue;
            }

            /* The consumer alone advances read_block; never release a slot
             * while a send references it. */
            if (queued > QUEUE_HIGH)
            {
                trimmed += queued - QUEUE_TARGET;
                tail = head - QUEUE_TARGET;
                __atomic_store_n(&read_block, tail, __ATOMIC_RELEASE);
                queued = QUEUE_TARGET;
            }

            if (!priming && queued == 0)
            {
                ++underruns;
                priming = TRUE;
            }
            if (priming && queued >= QUEUE_START)
                priming = FALSE;

            BOOL real_audio = !test_silence && !priming && queued != 0;
            const char *payload = real_audio
                ? (const char *)ring[tail & RING_MASK]
                : (const char *)silence;

            previous_phase = 2;
            INT total = 0;
            while (total < (INT)PCM_BLOCK_BYTES)
            {
                INT sent = NetDll_send(CALLER, client, payload + total,
                    (INT)PCM_BLOCK_BYTES - total, 0);
                if (sent <= 0)
                {
                    diag[14] = (unsigned int)NetDll_WSAGetLastError(CALLER);
                    goto session_cleanup;
                }
                total += sent;
            }
            ++sent_blocks;
            if (real_audio)
                __atomic_store_n(&read_block, tail + 1u, __ATOMIC_RELEASE);
            else
                ++silent_blocks;
            deadline += BLOCK_100NS;
        }

session_cleanup:
        __atomic_store_n(&session_active, 0u, __ATOMIC_RELEASE);
        if (client != INVALID_SOCKET)
        {
            NetDll_closesocket(CALLER, client);
            client = INVALID_SOCKET;
        }

        DbgPrint("[AudioRelay] Waiting for next client\n");
    }

cleanup:
    __atomic_store_n(&session_active, 0u, __ATOMIC_RELEASE);
    if (client != INVALID_SOCKET)
        NetDll_closesocket(CALLER, client);

    if (server != INVALID_SOCKET)
        NetDll_closesocket(CALLER, server);

    DbgPrint("[AudioRelay] Worker finished\n");

    ExTerminateThread(0);
}

BOOL DllMain(HANDLE Module, DWORD Reason, PVOID Reserved)
{
    (void)Module;
    (void)Reserved;

    if (Reason == DLL_PROCESS_ATTACH)
    {
        HANDLE thread = NULL;

        NTSTATUS status = ExCreateThread(
            &thread,
            0x10000,
            NULL,
            NULL,
            RelayThread,
            NULL,
            EX_CREATE_FLAG_SYSTEM | EX_CREATE_FLAG_PROCESSOR3);

        if (status < 0)
        {
            DbgPrint("[AudioRelay] Thread creation failed\n");
            return FALSE;
        }

        NtClose(thread);
    }

    return TRUE;
}
