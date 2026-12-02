/* SPDX-License-Identifier: GPL-2.0-only */
/*
 * Diagnostic wake sleep for arm64 Android. Requires CAP_WAKE_ALARM.
 * No libc or Android build needed:
 * clang --target=aarch64-linux-gnu -fuse-ld=lld -O2 -nostdlib -static \
 *   -ffreestanding -fno-stack-protector wake-sleep.c -o wake-sleep
 * CLOCK_BOOTTIME_ALARM includes suspend and wakes the device when due.
 * The kernel multiplexes this with other alarms; no direct RTC writes.
 */
#if !defined(__aarch64__) || !defined(__linux__)
#error This helper uses the Linux AArch64 syscall ABI
#endif

#define NR_READ 63
#define NR_EXIT 93
#define NR_TIMERFD_CREATE 85
#define NR_TIMERFD_SETTIME 86
#define CLOCK_BOOTTIME_ALARM 9
#define EINTR 4

static long call(long nr, long a, long b, long c, long d)
{
	register long x8 __asm__("x8") = nr;
	register long x0 __asm__("x0") = a;
	register long x1 __asm__("x1") = b;
	register long x2 __asm__("x2") = c;
	register long x3 __asm__("x3") = d;

	__asm__ volatile("svc #0" : "+r"(x0) : "r"(x8), "r"(x1), "r"(x2),
			 "r"(x3) : "memory");
	return x0;
}

__attribute__((used, noinline))
static long run(const long *stack)
{
	long seconds = 0, rc;
	unsigned long expirations;
	const char *arg;

	if (stack[0] != 2)
		return 2;
	arg = (const char *)stack[2];
	for (; *arg; arg++) {
		if (*arg < '0' || *arg > '9' || seconds > 3600)
			return 2;
		seconds = seconds * 10 + (*arg - '0');
	}
	if (seconds < 1 || seconds > 3600)
		return 2;

	const long timer[] = { 0, 0, seconds, 0 }; /* kernel itimerspec */
	long fd = call(NR_TIMERFD_CREATE, CLOCK_BOOTTIME_ALARM, 0, 0, 0);

	if (fd < 0)
		return 3;
	if (call(NR_TIMERFD_SETTIME, fd, 0, (long)timer, 0) < 0)
		return 4;
	do {
		rc = call(NR_READ, fd, (long)&expirations, sizeof(expirations), 0);
	} while (rc == -EINTR);
	return rc == sizeof(expirations) ? 0 : 5;
}

__asm__(".globl _start\n"
	"_start:\n"
	"mov x0, sp\n"
	"bl run\n"
	"mov x8, #" "93\n"
	"svc #0\n");
