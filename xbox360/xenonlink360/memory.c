#include <stddef.h>

void *memset(void *dest, int value, size_t count)
{
    volatile unsigned char *d = dest;

    while (count--)
        *d++ = (unsigned char)value;

    return dest;
}

void *memcpy(void *dest, const void *src, size_t count)
{
    volatile unsigned char *d = dest;
    const volatile unsigned char *s = src;

    while (count--)
        *d++ = *s++;

    return dest;
}
