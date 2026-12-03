/* Offline test adapter for op1emu/bfin_sim (GNU/ADI Blackfin simulator).
 * GPL-3.0-or-later, like the simulator linked by this test tool.
 * No device IO, firmware boot, syscall, or production renderer dependency.
 */
#include "sim-main.h"
#include "bfin-sim.h"
#include <setjmp.h>
#include <stdlib.h>
#include <string.h>

static unsigned char low[0x1000000], high[0x1c00000];
static struct bfin_cpu_state registers;
static struct _sim_cpu processor;
static struct sim_state state;
static jmp_buf stopped;
static int fault;

static void fail(int code) { fault = code; longjmp(stopped, 1); }
static void *memory(uint32_t addr, unsigned n) {
    if (addr < sizeof low && n <= sizeof low - addr) return low + addr;
    if (addr >= 0xfe000000 && addr < 0xffc00000 && n <= 0xffc00000u - addr)
        return high + (addr - 0xfe000000);
    return NULL;
}
unsigned sim_core_read_buffer(SIM_DESC s, sim_cpu *c, unsigned map, void *dst,
                              address_word addr, unsigned n) {
    void *src = memory(addr, n);
    if (!src) fail(100);
    memcpy(dst, src, n);
    return n;
}
unsigned sim_core_write_buffer(SIM_DESC s, sim_cpu *c, unsigned map, const void *src,
                               address_word addr, unsigned n) {
    void *dst = memory(addr, n);
    if (!dst) fail(101);
    memcpy(dst, src, n);
    return n;
}
void mmu_check_addr(SIM_CPU *c, bu32 addr, bool write, bool inst, int n) {
    if (!memory(addr, n)) fail(102);
}
void mmu_check_cache_addr(SIM_CPU *c, bu32 a, bool w, bool i) { fail(103); }
void mmu_process_fault(SIM_CPU *c, bu32 a, bool w, bool i, bool u, bool m) { fail(104); }
void cec_exception(SIM_CPU *c, int e) { fail(200 + e); }
void cec_hwerr(SIM_CPU *c, int e) { fail(300 + e); }
bool cec_is_user_mode(SIM_CPU *c) { return true; }
void cec_require_supervisor(SIM_CPU *c) { fail(400); }
void cec_latch(SIM_CPU *c, int i) { fail(401); }
void cec_return(SIM_CPU *c, int i) { fail(402); }
bu32 cec_cli(SIM_CPU *c) { fail(403); return 0; }
void cec_sti(SIM_CPU *c, bu32 i) { fail(404); }
void cec_push_reti(SIM_CPU *c) { fail(405); }
void cec_pop_reti(SIM_CPU *c) { fail(406); }
void bfin_trace_queue(SIM_CPU *c, bu32 s, bu32 d, int h) {}

void m9_reset(void) {
    memset(&registers, 0, sizeof registers);
    memset(low, 0, sizeof low);
    memset(high, 0, sizeof high);
    state.cpu = &processor;
    state.environment = USER_ENVIRONMENT;
    processor.state = &state;
    processor.arch_data = &registers;
    registers.dpregs[14] = 0xf00000; /* SP */
    registers.rets = 0x100; /* caller-selected stop, never executed */
}
int m9_write(uint32_t addr, const void *data, unsigned n) {
    void *dst = memory(addr, n);
    if (!dst) return -1;
    memcpy(dst, data, n);
    return 0;
}
int m9_read(uint32_t addr, void *data, unsigned n) {
    void *src = memory(addr, n);
    if (!src) return -1;
    memcpy(data, src, n);
    return 0;
}
void m9_reg(unsigned r, uint32_t v) { if (r < 16) registers.dpregs[r] = v; }
uint32_t m9_pc(void) { return registers.pc; }
/* The PC/loop-counter update follows GNU sim/bfin/interp.c step_once. */
int m9_run(uint32_t entry, unsigned limit) {
    registers.pc = entry;
    fault = 0;
    if (setjmp(stopped)) return -fault;
    for (unsigned count = 0; count < limit; ++count) {
        SIM_CPU *cpu = &processor;
        const bu32 oldpc = registers.pc;
        if (oldpc == 0x100) return count;
        registers.did_jump = false;
        const bu32 len = interp_insn_bfin(cpu, oldpc);
        if (!registers.did_jump) registers.pc = hwloop_get_next_pc(cpu, oldpc, len);
        for (int i = 1; i >= 0; --i) if (registers.lc[i] && oldpc == registers.lb[i]) {
            if (--registers.lc[i]) break;
        }
    }
    return -500;
}
