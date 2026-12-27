#include "deferred.c"
#include "engine.h"
static w2c_engine0x2Esimd0x2Edeferred g_def;
static w2c_engine0x2Esimd *g_prim = NULL;
void bridge_init(w2c_engine0x2Esimd *p) { g_prim = p; }
void bridge_deferred_instantiate(w2c_engine0x2Esimd *prim) {
    g_prim = prim;
    wasm2c_engine0x2Esimd0x2Edeferred_instantiate(&g_def, (struct w2c_primary*)prim);
}
wasm_rt_funcref_table_t* w2c_primary_0x5F_cbs_a(struct w2c_primary *p) { (void)p; return &g_prim->w2c_0x5F_cbs_a; }
u32* w2c_primary_0x5F_cbs_b(struct w2c_primary *p) { (void)p; return &g_prim->w2c_0x5F_cbs_b; }
wasm_rt_funcref_table_t* w2c_primary_0x5F_cbs_ma(struct w2c_primary *p) { (void)p; return &g_prim->w2c_0x5F_cbs_ma; }
wasm_rt_externref_table_t* w2c_primary_0x5F_wbindgen_externrefs(struct w2c_primary *p) { (void)p; return &g_prim->w2c_0x5F_wbindgen_externrefs; }
wasm_rt_memory_t* w2c_primary_memory(struct w2c_primary *p) { (void)p; return &g_prim->w2c_memory; }
void w2c_placeholder0x2Edeferred_0(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { w2c_engine0x2Esimd0x2Edeferred_f354(&g_def, a1, a2); }
void w2c_placeholder0x2Edeferred_1(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { w2c_engine0x2Esimd0x2Edeferred_f394(&g_def, a1, a2); }
void w2c_placeholder0x2Edeferred_10(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3) { w2c_engine0x2Esimd0x2Edeferred_f292(&g_def, a1, a2, a3); }
u32 w2c_placeholder0x2Edeferred_100(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f305(&g_def, a1, a2); }
u32 w2c_placeholder0x2Edeferred_101(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3, u32 a4) { return w2c_engine0x2Esimd0x2Edeferred_f312(&g_def, a1, a2, a3, a4); }
u32 w2c_placeholder0x2Edeferred_102(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f363(&g_def, a1, a2); }
u32 w2c_placeholder0x2Edeferred_103(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f155(&g_def, a1, a2); }
u32 w2c_placeholder0x2Edeferred_104(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f364(&g_def, a1, a2); }
u64 w2c_placeholder0x2Edeferred_105(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3) { return w2c_engine0x2Esimd0x2Edeferred_f321(&g_def, a1, a2, a3); }
u64 w2c_placeholder0x2Edeferred_106(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3) { return w2c_engine0x2Esimd0x2Edeferred_f322(&g_def, a1, a2, a3); }
u64 w2c_placeholder0x2Edeferred_107(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3) { return w2c_engine0x2Esimd0x2Edeferred_f301(&g_def, a1, a2, a3); }
u64 w2c_placeholder0x2Edeferred_108(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3) { return w2c_engine0x2Esimd0x2Edeferred_f323(&g_def, a1, a2, a3); }
u64 w2c_placeholder0x2Edeferred_109(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3) { return w2c_engine0x2Esimd0x2Edeferred_f283(&g_def, a1, a2, a3); }
void w2c_placeholder0x2Edeferred_11(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3) { w2c_engine0x2Esimd0x2Edeferred_f356(&g_def, a1, a2, a3); }
u64 w2c_placeholder0x2Edeferred_110(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3) { return w2c_engine0x2Esimd0x2Edeferred_f338(&g_def, a1, a2, a3); }
u32 w2c_placeholder0x2Edeferred_111(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f306(&g_def, a1, a2); }
u32 w2c_placeholder0x2Edeferred_112(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f143(&g_def, a1, a2); }
void w2c_placeholder0x2Edeferred_113(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { w2c_engine0x2Esimd0x2Edeferred_f353(&g_def, a1); }
void w2c_placeholder0x2Edeferred_114(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { w2c_engine0x2Esimd0x2Edeferred_f332(&g_def, a1); }
u32 w2c_placeholder0x2Edeferred_115(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f397(&g_def, a1, a2); }
u32 w2c_placeholder0x2Edeferred_116(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f398(&g_def, a1, a2); }
u64 w2c_placeholder0x2Edeferred_117(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { return w2c_engine0x2Esimd0x2Edeferred_f227(&g_def, a1); }
f32 w2c_placeholder0x2Edeferred_118(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { return w2c_engine0x2Esimd0x2Edeferred_f232(&g_def, a1); }
void w2c_placeholder0x2Edeferred_119(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { w2c_engine0x2Esimd0x2Edeferred_f254(&g_def, a1, a2); }
void w2c_placeholder0x2Edeferred_12(struct w2c_placeholder0x2Edeferred* placeholder) { w2c_engine0x2Esimd0x2Edeferred_f381(&g_def); }
void w2c_placeholder0x2Edeferred_120(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u64 a2, u32 a3, u32 a4) { w2c_engine0x2Esimd0x2Edeferred_f146(&g_def, a1, a2, a3, a4); }
u64 w2c_placeholder0x2Edeferred_121(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u64 a2, u32 a3, u32 a4) { return w2c_engine0x2Esimd0x2Edeferred_f140(&g_def, a1, a2, a3, a4); }
u32 w2c_placeholder0x2Edeferred_122(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3) { return w2c_engine0x2Esimd0x2Edeferred_f208(&g_def, a1, a2, a3); }
u32 w2c_placeholder0x2Edeferred_123(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f367(&g_def, a1, a2); }
u32 w2c_placeholder0x2Edeferred_124(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f385(&g_def, a1, a2); }
u32 w2c_placeholder0x2Edeferred_125(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f386(&g_def, a1, a2); }
u32 w2c_placeholder0x2Edeferred_126(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f387(&g_def, a1, a2); }
u32 w2c_placeholder0x2Edeferred_127(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f288(&g_def, a1, a2); }
void w2c_placeholder0x2Edeferred_128(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { w2c_engine0x2Esimd0x2Edeferred_f384(&g_def, a1); }
void w2c_placeholder0x2Edeferred_129(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3, u32 a4, u32 a5, u32 a6, u32 a7) { w2c_engine0x2Esimd0x2Edeferred_f417(&g_def, a1, a2, a3, a4, a5, a6, a7); }
void w2c_placeholder0x2Edeferred_13(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3) { w2c_engine0x2Esimd0x2Edeferred_f131(&g_def, a1, a2, a3); }
void w2c_placeholder0x2Edeferred_130(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3, u32 a4, u32 a5, u32 a6, u32 a7) { w2c_engine0x2Esimd0x2Edeferred_f118(&g_def, a1, a2, a3, a4, a5, a6, a7); }
void w2c_placeholder0x2Edeferred_131(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { w2c_engine0x2Esimd0x2Edeferred_f369(&g_def, a1, a2); }
void w2c_placeholder0x2Edeferred_132(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { w2c_engine0x2Esimd0x2Edeferred_f370(&g_def, a1, a2); }
u32 w2c_placeholder0x2Edeferred_133(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3) { return w2c_engine0x2Esimd0x2Edeferred_f204(&g_def, a1, a2, a3); }
u32 w2c_placeholder0x2Edeferred_134(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f334(&g_def, a1, a2); }
u32 w2c_placeholder0x2Edeferred_135(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3, u32 a4, u32 a5) { return w2c_engine0x2Esimd0x2Edeferred_f311(&g_def, a1, a2, a3, a4, a5); }
u32 w2c_placeholder0x2Edeferred_136(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f309(&g_def, a1, a2); }
void w2c_placeholder0x2Edeferred_137(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { w2c_engine0x2Esimd0x2Edeferred_f275(&g_def, a1); }
u32 w2c_placeholder0x2Edeferred_138(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f184(&g_def, a1, a2); }
u32 w2c_placeholder0x2Edeferred_139(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3) { return w2c_engine0x2Esimd0x2Edeferred_f225(&g_def, a1, a2, a3); }
void w2c_placeholder0x2Edeferred_14(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3) { w2c_engine0x2Esimd0x2Edeferred_f177(&g_def, a1, a2, a3); }
void w2c_placeholder0x2Edeferred_140(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u64 a2) { w2c_engine0x2Esimd0x2Edeferred_f286(&g_def, a1, a2); }
void w2c_placeholder0x2Edeferred_141(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { w2c_engine0x2Esimd0x2Edeferred_f268(&g_def, a1); }
u32 w2c_placeholder0x2Edeferred_142(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f396(&g_def, a1, a2); }
u32 w2c_placeholder0x2Edeferred_143(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { return w2c_engine0x2Esimd0x2Edeferred_f273(&g_def, a1); }
u32 w2c_placeholder0x2Edeferred_144(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { return w2c_engine0x2Esimd0x2Edeferred_f272(&g_def, a1); }
f64 w2c_placeholder0x2Edeferred_145(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { return w2c_engine0x2Esimd0x2Edeferred_f223(&g_def, a1); }
void w2c_placeholder0x2Edeferred_146(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { w2c_engine0x2Esimd0x2Edeferred_f199(&g_def, a1, a2); }
void w2c_placeholder0x2Edeferred_147(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { w2c_engine0x2Esimd0x2Edeferred_f372(&g_def, a1, a2); }
u32 w2c_placeholder0x2Edeferred_148(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3) { return w2c_engine0x2Esimd0x2Edeferred_f329(&g_def, a1, a2, a3); }
u32 w2c_placeholder0x2Edeferred_149(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f289(&g_def, a1, a2); }
void w2c_placeholder0x2Edeferred_15(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { w2c_engine0x2Esimd0x2Edeferred_f378(&g_def, a1); }
void w2c_placeholder0x2Edeferred_150(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { w2c_engine0x2Esimd0x2Edeferred_f371(&g_def, a1); }
u32 w2c_placeholder0x2Edeferred_151(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { return w2c_engine0x2Esimd0x2Edeferred_f281(&g_def, a1); }
u32 w2c_placeholder0x2Edeferred_152(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { return w2c_engine0x2Esimd0x2Edeferred_f271(&g_def, a1); }
void w2c_placeholder0x2Edeferred_153(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { w2c_engine0x2Esimd0x2Edeferred_f211(&g_def, a1, a2); }
u32 w2c_placeholder0x2Edeferred_154(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3) { return w2c_engine0x2Esimd0x2Edeferred_f165(&g_def, a1, a2, a3); }
u32 w2c_placeholder0x2Edeferred_155(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f307(&g_def, a1, a2); }
u32 w2c_placeholder0x2Edeferred_156(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f308(&g_def, a1, a2); }
void w2c_placeholder0x2Edeferred_157(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3, u32 a4) { w2c_engine0x2Esimd0x2Edeferred_f414(&g_def, a1, a2, a3, a4); }
void w2c_placeholder0x2Edeferred_158(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3, u32 a4, u32 a5) { w2c_engine0x2Esimd0x2Edeferred_f85(&g_def, a1, a2, a3, a4, a5); }
void w2c_placeholder0x2Edeferred_159(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { w2c_engine0x2Esimd0x2Edeferred_f265(&g_def, a1); }
void w2c_placeholder0x2Edeferred_16(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { w2c_engine0x2Esimd0x2Edeferred_f238(&g_def, a1); }
void w2c_placeholder0x2Edeferred_160(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3, u32 a4) { w2c_engine0x2Esimd0x2Edeferred_f123(&g_def, a1, a2, a3, a4); }
void w2c_placeholder0x2Edeferred_161(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3, u32 a4, u32 a5) { w2c_engine0x2Esimd0x2Edeferred_f72(&g_def, a1, a2, a3, a4, a5); }
void w2c_placeholder0x2Edeferred_162(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3, u32 a4) { w2c_engine0x2Esimd0x2Edeferred_f156(&g_def, a1, a2, a3, a4); }
void w2c_placeholder0x2Edeferred_163(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3, u32 a4, u32 a5) { w2c_engine0x2Esimd0x2Edeferred_f250(&g_def, a1, a2, a3, a4, a5); }
void w2c_placeholder0x2Edeferred_164(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3, u32 a4) { w2c_engine0x2Esimd0x2Edeferred_f221(&g_def, a1, a2, a3, a4); }
void w2c_placeholder0x2Edeferred_165(struct w2c_placeholder0x2Edeferred* placeholder) { w2c_engine0x2Esimd0x2Edeferred_f406(&g_def); }
u32 w2c_placeholder0x2Edeferred_166(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f192(&g_def, a1, a2); }
u32 w2c_placeholder0x2Edeferred_167(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f365(&g_def, a1, a2); }
void w2c_placeholder0x2Edeferred_168(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { w2c_engine0x2Esimd0x2Edeferred_f346(&g_def, a1); }
u32 w2c_placeholder0x2Edeferred_169(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3) { return w2c_engine0x2Esimd0x2Edeferred_f259(&g_def, a1, a2, a3); }
void w2c_placeholder0x2Edeferred_17(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { w2c_engine0x2Esimd0x2Edeferred_f379(&g_def, a1); }
u32 w2c_placeholder0x2Edeferred_170(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f175(&g_def, a1, a2); }
u32 w2c_placeholder0x2Edeferred_171(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3) { return w2c_engine0x2Esimd0x2Edeferred_f373(&g_def, a1, a2, a3); }
u32 w2c_placeholder0x2Edeferred_172(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f391(&g_def, a1, a2); }
u32 w2c_placeholder0x2Edeferred_173(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f340(&g_def, a1, a2); }
u32 w2c_placeholder0x2Edeferred_174(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f152(&g_def, a1, a2); }
u32 w2c_placeholder0x2Edeferred_175(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f142(&g_def, a1, a2); }
u32 w2c_placeholder0x2Edeferred_176(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f209(&g_def, a1, a2); }
u32 w2c_placeholder0x2Edeferred_177(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f162(&g_def, a1, a2); }
u32 w2c_placeholder0x2Edeferred_178(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f366(&g_def, a1, a2); }
u32 w2c_placeholder0x2Edeferred_179(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f282(&g_def, a1, a2); }
void w2c_placeholder0x2Edeferred_18(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { w2c_engine0x2Esimd0x2Edeferred_f380(&g_def, a1); }
u32 w2c_placeholder0x2Edeferred_180(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3) { return w2c_engine0x2Esimd0x2Edeferred_f178(&g_def, a1, a2, a3); }
u32 w2c_placeholder0x2Edeferred_181(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f341(&g_def, a1, a2); }
u32 w2c_placeholder0x2Edeferred_182(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3) { return w2c_engine0x2Esimd0x2Edeferred_f374(&g_def, a1, a2, a3); }
void w2c_placeholder0x2Edeferred_183(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { w2c_engine0x2Esimd0x2Edeferred_f399(&g_def, a1, a2); }
u32 w2c_placeholder0x2Edeferred_184(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f393(&g_def, a1, a2); }
u32 w2c_placeholder0x2Edeferred_185(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f160(&g_def, a1, a2); }
u32 w2c_placeholder0x2Edeferred_186(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3) { return w2c_engine0x2Esimd0x2Edeferred_f375(&g_def, a1, a2, a3); }
void w2c_placeholder0x2Edeferred_187(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { w2c_engine0x2Esimd0x2Edeferred_f285(&g_def, a1, a2); }
void w2c_placeholder0x2Edeferred_188(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { w2c_engine0x2Esimd0x2Edeferred_f368(&g_def, a1, a2); }
void w2c_placeholder0x2Edeferred_189(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { w2c_engine0x2Esimd0x2Edeferred_f392(&g_def, a1, a2); }
u64 w2c_placeholder0x2Edeferred_19(struct w2c_placeholder0x2Edeferred* placeholder, u64 a1) { return w2c_engine0x2Esimd0x2Edeferred_f99(&g_def, a1); }
void w2c_placeholder0x2Edeferred_190(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { w2c_engine0x2Esimd0x2Edeferred_f342(&g_def, a1); }
u32 w2c_placeholder0x2Edeferred_191(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f298(&g_def, a1, a2); }
void w2c_placeholder0x2Edeferred_192(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { w2c_engine0x2Esimd0x2Edeferred_f195(&g_def, a1, a2); }
void w2c_placeholder0x2Edeferred_193(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { w2c_engine0x2Esimd0x2Edeferred_f226(&g_def, a1, a2); }
void w2c_placeholder0x2Edeferred_194(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { w2c_engine0x2Esimd0x2Edeferred_f400(&g_def, a1, a2); }
void w2c_placeholder0x2Edeferred_195(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { w2c_engine0x2Esimd0x2Edeferred_f360(&g_def, a1, a2); }
void w2c_placeholder0x2Edeferred_196(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { w2c_engine0x2Esimd0x2Edeferred_f359(&g_def, a1, a2); }
u32 w2c_placeholder0x2Edeferred_197(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3) { return w2c_engine0x2Esimd0x2Edeferred_f260(&g_def, a1, a2, a3); }
u32 w2c_placeholder0x2Edeferred_198(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f161(&g_def, a1, a2); }
u32 w2c_placeholder0x2Edeferred_199(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3) { return w2c_engine0x2Esimd0x2Edeferred_f376(&g_def, a1, a2, a3); }
void w2c_placeholder0x2Edeferred_2(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3) { w2c_engine0x2Esimd0x2Edeferred_f262(&g_def, a1, a2, a3); }
void w2c_placeholder0x2Edeferred_20(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3, u32 a4, u32 a5) { w2c_engine0x2Esimd0x2Edeferred_f113(&g_def, a1, a2, a3, a4, a5); }
u32 w2c_placeholder0x2Edeferred_200(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f395(&g_def, a1, a2); }
u32 w2c_placeholder0x2Edeferred_201(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f357(&g_def, a1, a2); }
u32 w2c_placeholder0x2Edeferred_202(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f115(&g_def, a1, a2); }
u32 w2c_placeholder0x2Edeferred_203(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f214(&g_def, a1, a2); }
u32 w2c_placeholder0x2Edeferred_204(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f361(&g_def, a1, a2); }
u32 w2c_placeholder0x2Edeferred_205(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f176(&g_def, a1, a2); }
u32 w2c_placeholder0x2Edeferred_206(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3) { return w2c_engine0x2Esimd0x2Edeferred_f103(&g_def, a1, a2, a3); }
u32 w2c_placeholder0x2Edeferred_207(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f274(&g_def, a1, a2); }
u32 w2c_placeholder0x2Edeferred_208(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3) { return w2c_engine0x2Esimd0x2Edeferred_f383(&g_def, a1, a2, a3); }
u32 w2c_placeholder0x2Edeferred_209(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f401(&g_def, a1, a2); }
u32 w2c_placeholder0x2Edeferred_21(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f126(&g_def, a1, a2); }
u32 w2c_placeholder0x2Edeferred_210(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { return w2c_engine0x2Esimd0x2Edeferred_f405(&g_def, a1); }
u32 w2c_placeholder0x2Edeferred_211(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { return w2c_engine0x2Esimd0x2Edeferred_f404(&g_def, a1); }
void w2c_placeholder0x2Edeferred_22(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3, u32 a4, u32 a5) { w2c_engine0x2Esimd0x2Edeferred_f257(&g_def, a1, a2, a3, a4, a5); }
void w2c_placeholder0x2Edeferred_23(struct w2c_placeholder0x2Edeferred* placeholder) { w2c_engine0x2Esimd0x2Edeferred_f390(&g_def); }
void w2c_placeholder0x2Edeferred_24(struct w2c_placeholder0x2Edeferred* placeholder) { w2c_engine0x2Esimd0x2Edeferred_f389(&g_def); }
void w2c_placeholder0x2Edeferred_25(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { w2c_engine0x2Esimd0x2Edeferred_f287(&g_def, a1); }
void w2c_placeholder0x2Edeferred_26(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { w2c_engine0x2Esimd0x2Edeferred_f388(&g_def, a1, a2); }
void w2c_placeholder0x2Edeferred_27(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { w2c_engine0x2Esimd0x2Edeferred_f266(&g_def, a1); }
void w2c_placeholder0x2Edeferred_28(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { w2c_engine0x2Esimd0x2Edeferred_f212(&g_def, a1); }
void w2c_placeholder0x2Edeferred_29(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { w2c_engine0x2Esimd0x2Edeferred_f304(&g_def, a1); }
void w2c_placeholder0x2Edeferred_3(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3) { w2c_engine0x2Esimd0x2Edeferred_f263(&g_def, a1, a2, a3); }
void w2c_placeholder0x2Edeferred_30(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { w2c_engine0x2Esimd0x2Edeferred_f240(&g_def, a1); }
void w2c_placeholder0x2Edeferred_31(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { w2c_engine0x2Esimd0x2Edeferred_f297(&g_def, a1); }
void w2c_placeholder0x2Edeferred_32(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { w2c_engine0x2Esimd0x2Edeferred_f302(&g_def, a1); }
void w2c_placeholder0x2Edeferred_33(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3) { w2c_engine0x2Esimd0x2Edeferred_f293(&g_def, a1, a2, a3); }
void w2c_placeholder0x2Edeferred_34(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { w2c_engine0x2Esimd0x2Edeferred_f325(&g_def, a1); }
void w2c_placeholder0x2Edeferred_35(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { w2c_engine0x2Esimd0x2Edeferred_f324(&g_def, a1); }
void w2c_placeholder0x2Edeferred_36(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { w2c_engine0x2Esimd0x2Edeferred_f236(&g_def, a1); }
void w2c_placeholder0x2Edeferred_37(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { w2c_engine0x2Esimd0x2Edeferred_f171(&g_def, a1, a2); }
void w2c_placeholder0x2Edeferred_38(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { w2c_engine0x2Esimd0x2Edeferred_f185(&g_def, a1, a2); }
void w2c_placeholder0x2Edeferred_39(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { w2c_engine0x2Esimd0x2Edeferred_f206(&g_def, a1, a2); }
void w2c_placeholder0x2Edeferred_4(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { w2c_engine0x2Esimd0x2Edeferred_f377(&g_def, a1); }
void w2c_placeholder0x2Edeferred_40(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { w2c_engine0x2Esimd0x2Edeferred_f196(&g_def, a1, a2); }
void w2c_placeholder0x2Edeferred_41(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { w2c_engine0x2Esimd0x2Edeferred_f187(&g_def, a1, a2); }
void w2c_placeholder0x2Edeferred_42(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { w2c_engine0x2Esimd0x2Edeferred_f207(&g_def, a1, a2); }
void w2c_placeholder0x2Edeferred_43(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { w2c_engine0x2Esimd0x2Edeferred_f193(&g_def, a1, a2); }
void w2c_placeholder0x2Edeferred_44(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { w2c_engine0x2Esimd0x2Edeferred_f188(&g_def, a1, a2); }
u32 w2c_placeholder0x2Edeferred_45(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3) { return w2c_engine0x2Esimd0x2Edeferred_f216(&g_def, a1, a2, a3); }
u32 w2c_placeholder0x2Edeferred_46(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3) { return w2c_engine0x2Esimd0x2Edeferred_f167(&g_def, a1, a2, a3); }
u32 w2c_placeholder0x2Edeferred_47(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { return w2c_engine0x2Esimd0x2Edeferred_f169(&g_def, a1); }
u32 w2c_placeholder0x2Edeferred_48(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { return w2c_engine0x2Esimd0x2Edeferred_f174(&g_def, a1); }
u32 w2c_placeholder0x2Edeferred_49(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3) { return w2c_engine0x2Esimd0x2Edeferred_f151(&g_def, a1, a2, a3); }
u64 w2c_placeholder0x2Edeferred_5(struct w2c_placeholder0x2Edeferred* placeholder, u64 a1, u64 a2, u32 a3) { return w2c_engine0x2Esimd0x2Edeferred_f116(&g_def, a1, a2, a3); }
u32 w2c_placeholder0x2Edeferred_50(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3, u32 a4) { return w2c_engine0x2Esimd0x2Edeferred_f139(&g_def, a1, a2, a3, a4); }
wasm_rt_externref_t w2c_placeholder0x2Edeferred_51(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3, u32 a4, u32 a5, u32 a6) { return w2c_engine0x2Esimd0x2Edeferred_f347(&g_def, a1, a2, a3, a4, a5, a6); }
u32 w2c_placeholder0x2Edeferred_52(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { return w2c_engine0x2Esimd0x2Edeferred_f148(&g_def, a1); }
struct wasm_multi_ii w2c_placeholder0x2Edeferred_53(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3, u32 a4, u32 a5, u32 a6) { return w2c_engine0x2Esimd0x2Edeferred_f316(&g_def, a1, a2, a3, a4, a5, a6); }
wasm_rt_externref_t w2c_placeholder0x2Edeferred_54(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3, u32 a4, u32 a5, u32 a6) { return w2c_engine0x2Esimd0x2Edeferred_f348(&g_def, a1, a2, a3, a4, a5, a6); }
wasm_rt_externref_t w2c_placeholder0x2Edeferred_55(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3, u32 a4, u32 a5) { return w2c_engine0x2Esimd0x2Edeferred_f355(&g_def, a1, a2, a3, a4, a5); }
u32 w2c_placeholder0x2Edeferred_56(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { return w2c_engine0x2Esimd0x2Edeferred_f186(&g_def, a1); }
struct wasm_multi_ii w2c_placeholder0x2Edeferred_57(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { return w2c_engine0x2Esimd0x2Edeferred_f335(&g_def, a1); }
void w2c_placeholder0x2Edeferred_58(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3) { w2c_engine0x2Esimd0x2Edeferred_f256(&g_def, a1, a2, a3); }
u32 w2c_placeholder0x2Edeferred_59(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f243(&g_def, a1, a2); }
void w2c_placeholder0x2Edeferred_6(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { w2c_engine0x2Esimd0x2Edeferred_f339(&g_def, a1); }
u32 w2c_placeholder0x2Edeferred_60(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { return w2c_engine0x2Esimd0x2Edeferred_f245(&g_def, a1); }
wasm_rt_externref_t w2c_placeholder0x2Edeferred_61(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3, u32 a4, u32 a5, u32 a6) { return w2c_engine0x2Esimd0x2Edeferred_f349(&g_def, a1, a2, a3, a4, a5, a6); }
u32 w2c_placeholder0x2Edeferred_62(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { return w2c_engine0x2Esimd0x2Edeferred_f222(&g_def, a1); }
wasm_rt_externref_t w2c_placeholder0x2Edeferred_63(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, wasm_rt_externref_t a3) { return w2c_engine0x2Esimd0x2Edeferred_f344(&g_def, a1, a2, a3); }
wasm_rt_externref_t w2c_placeholder0x2Edeferred_64(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3, u32 a4, u32 a5, u32 a6) { return w2c_engine0x2Esimd0x2Edeferred_f350(&g_def, a1, a2, a3, a4, a5, a6); }
wasm_rt_externref_t w2c_placeholder0x2Edeferred_65(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, wasm_rt_externref_t a3) { return w2c_engine0x2Esimd0x2Edeferred_f345(&g_def, a1, a2, a3); }
u32 w2c_placeholder0x2Edeferred_66(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3, u32 a4, u32 a5) { return w2c_engine0x2Esimd0x2Edeferred_f163(&g_def, a1, a2, a3, a4, a5); }
struct wasm_multi_ii w2c_placeholder0x2Edeferred_67(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3, u32 a4, u32 a5, u32 a6, u32 a7, u32 a8) { return w2c_engine0x2Esimd0x2Edeferred_f310(&g_def, a1, a2, a3, a4, a5, a6, a7, a8); }
u32 w2c_placeholder0x2Edeferred_68(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3, u32 a4, u32 a5) { return w2c_engine0x2Esimd0x2Edeferred_f189(&g_def, a1, a2, a3, a4, a5); }
struct wasm_multi_ii w2c_placeholder0x2Edeferred_69(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3, u32 a4, u32 a5) { return w2c_engine0x2Esimd0x2Edeferred_f331(&g_def, a1, a2, a3, a4, a5); }
void w2c_placeholder0x2Edeferred_7(struct w2c_placeholder0x2Edeferred* placeholder) { w2c_engine0x2Esimd0x2Edeferred_f343(&g_def); }
struct wasm_multi_ii w2c_placeholder0x2Edeferred_70(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3, u32 a4, u32 a5, u32 a6, u32 a7, u32 a8, u32 a9, u32 a10) { return w2c_engine0x2Esimd0x2Edeferred_f300(&g_def, a1, a2, a3, a4, a5, a6, a7, a8, a9, a10); }
u32 w2c_placeholder0x2Edeferred_71(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3, u32 a4, u32 a5) { return w2c_engine0x2Esimd0x2Edeferred_f190(&g_def, a1, a2, a3, a4, a5); }
struct wasm_multi_ii w2c_placeholder0x2Edeferred_72(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3, u32 a4, u32 a5, u32 a6, u32 a7) { return w2c_engine0x2Esimd0x2Edeferred_f314(&g_def, a1, a2, a3, a4, a5, a6, a7); }
struct wasm_multi_ii w2c_placeholder0x2Edeferred_73(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3, u32 a4, u32 a5, u32 a6, u32 a7) { return w2c_engine0x2Esimd0x2Edeferred_f313(&g_def, a1, a2, a3, a4, a5, a6, a7); }
u32 w2c_placeholder0x2Edeferred_74(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3) { return w2c_engine0x2Esimd0x2Edeferred_f197(&g_def, a1, a2, a3); }
struct wasm_multi_ii w2c_placeholder0x2Edeferred_75(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3, u32 a4, u32 a5, u32 a6, u32 a7, u32 a8, u32 a9, u32 a10, u32 a11) { return w2c_engine0x2Esimd0x2Edeferred_f296(&g_def, a1, a2, a3, a4, a5, a6, a7, a8, a9, a10, a11); }
wasm_rt_externref_t w2c_placeholder0x2Edeferred_76(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3, u32 a4, u32 a5, u32 a6) { return w2c_engine0x2Esimd0x2Edeferred_f351(&g_def, a1, a2, a3, a4, a5, a6); }
u32 w2c_placeholder0x2Edeferred_77(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { return w2c_engine0x2Esimd0x2Edeferred_f179(&g_def, a1); }
wasm_rt_externref_t w2c_placeholder0x2Edeferred_78(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3, u32 a4, u32 a5, u32 a6) { return w2c_engine0x2Esimd0x2Edeferred_f352(&g_def, a1, a2, a3, a4, a5, a6); }
struct wasm_multi_ii w2c_placeholder0x2Edeferred_79(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3, u32 a4, u32 a5, u32 a6, u32 a7, u32 a8, u32 a9, u32 a10, u32 a11, u32 a12) { return w2c_engine0x2Esimd0x2Edeferred_f294(&g_def, a1, a2, a3, a4, a5, a6, a7, a8, a9, a10, a11, a12); }
void w2c_placeholder0x2Edeferred_8(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3, u32 a4) { w2c_engine0x2Esimd0x2Edeferred_f76(&g_def, a1, a2, a3, a4); }
u32 w2c_placeholder0x2Edeferred_80(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { return w2c_engine0x2Esimd0x2Edeferred_f180(&g_def, a1); }
u32 w2c_placeholder0x2Edeferred_81(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f230(&g_def, a1, a2); }
void w2c_placeholder0x2Edeferred_82(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3) { w2c_engine0x2Esimd0x2Edeferred_f213(&g_def, a1, a2, a3); }
u32 w2c_placeholder0x2Edeferred_83(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f157(&g_def, a1, a2); }
struct wasm_multi_ii w2c_placeholder0x2Edeferred_84(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { return w2c_engine0x2Esimd0x2Edeferred_f336(&g_def, a1); }
f32 w2c_placeholder0x2Edeferred_85(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { return w2c_engine0x2Esimd0x2Edeferred_f217(&g_def, a1); }
f64 w2c_placeholder0x2Edeferred_86(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { return w2c_engine0x2Esimd0x2Edeferred_f218(&g_def, a1); }
void w2c_placeholder0x2Edeferred_87(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { w2c_engine0x2Esimd0x2Edeferred_f166(&g_def, a1, a2); }
u32 w2c_placeholder0x2Edeferred_88(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3, u32 a4) { return w2c_engine0x2Esimd0x2Edeferred_f231(&g_def, a1, a2, a3, a4); }
u32 w2c_placeholder0x2Edeferred_89(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2) { return w2c_engine0x2Esimd0x2Edeferred_f205(&g_def, a1, a2); }
void w2c_placeholder0x2Edeferred_9(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3, u32 a4) { w2c_engine0x2Esimd0x2Edeferred_f147(&g_def, a1, a2, a3, a4); }
struct wasm_multi_ii w2c_placeholder0x2Edeferred_90(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { return w2c_engine0x2Esimd0x2Edeferred_f337(&g_def, a1); }
f64 w2c_placeholder0x2Edeferred_91(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { return w2c_engine0x2Esimd0x2Edeferred_f194(&g_def, a1); }
struct wasm_multi_ii w2c_placeholder0x2Edeferred_92(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3, u32 a4, u32 a5, u32 a6) { return w2c_engine0x2Esimd0x2Edeferred_f318(&g_def, a1, a2, a3, a4, a5, a6); }
struct wasm_multi_ii w2c_placeholder0x2Edeferred_93(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3, u32 a4, u32 a5, u32 a6) { return w2c_engine0x2Esimd0x2Edeferred_f315(&g_def, a1, a2, a3, a4, a5, a6); }
u32 w2c_placeholder0x2Edeferred_94(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { return w2c_engine0x2Esimd0x2Edeferred_f172(&g_def, a1); }
struct wasm_multi_ii w2c_placeholder0x2Edeferred_95(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3, u32 a4, u32 a5, u32 a6) { return w2c_engine0x2Esimd0x2Edeferred_f320(&g_def, a1, a2, a3, a4, a5, a6); }
struct wasm_multi_ii w2c_placeholder0x2Edeferred_96(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3, u32 a4, u32 a5, u32 a6) { return w2c_engine0x2Esimd0x2Edeferred_f319(&g_def, a1, a2, a3, a4, a5, a6); }
u32 w2c_placeholder0x2Edeferred_97(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1) { return w2c_engine0x2Esimd0x2Edeferred_f181(&g_def, a1); }
struct wasm_multi_ii w2c_placeholder0x2Edeferred_98(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3, u32 a4) { return w2c_engine0x2Esimd0x2Edeferred_f333(&g_def, a1, a2, a3, a4); }
struct wasm_multi_ii w2c_placeholder0x2Edeferred_99(struct w2c_placeholder0x2Edeferred* placeholder, u32 a1, u32 a2, u32 a3, u32 a4, u32 a5) { return w2c_engine0x2Esimd0x2Edeferred_f330(&g_def, a1, a2, a3, a4, a5); }

/* cb imports from primary */
f32 w2c_primary_0x5F_cbs_0x24(struct w2c_primary* prim, u32 a1, u32 a2, u32 a3) { return w2c_engine0x2Esimd_0x5F_cbs_0x24(g_prim, a1, a2, a3); }
void w2c_primary_0x5F_cbs_A(struct w2c_primary* prim, u32 a1, u32 a2, u32 a3, u32 a4, u32 a5, u32 a6) { w2c_engine0x2Esimd_0x5F_cbs_A(g_prim, a1, a2, a3, a4, a5, a6); }
u32 w2c_primary_0x5F_cbs_B(struct w2c_primary* prim, u32 a1, u32 a2, u32 a3, u32 a4) { return w2c_engine0x2Esimd_0x5F_cbs_B(g_prim, a1, a2, a3, a4); }
void w2c_primary_0x5F_cbs_C(struct w2c_primary* prim, u32 a1, u32 a2, u32 a3, u32 a4) { w2c_engine0x2Esimd_0x5F_cbs_C(g_prim, a1, a2, a3, a4); }
f64 w2c_primary_0x5F_cbs_D(struct w2c_primary* prim, u32 a1, u32 a2, u32 a3, f64 a4) { return w2c_engine0x2Esimd_0x5F_cbs_D(g_prim, a1, a2, a3, a4); }
f32 w2c_primary_0x5F_cbs_E(struct w2c_primary* prim, f32 a1) { return w2c_engine0x2Esimd_0x5F_cbs_E(g_prim, a1); }
void w2c_primary_0x5F_cbs_F(struct w2c_primary* prim, u32 a1) { w2c_engine0x2Esimd_0x5F_cbs_F(g_prim, a1); }
void w2c_primary_0x5F_cbs_G(struct w2c_primary* prim, u32 a1) { w2c_engine0x2Esimd_0x5F_cbs_G(g_prim, a1); }
f64 w2c_primary_0x5F_cbs_H(struct w2c_primary* prim, u32 a1, f64 a2, f64 a3, f64 a4) { return w2c_engine0x2Esimd_0x5F_cbs_H(g_prim, a1, a2, a3, a4); }
f32 w2c_primary_0x5F_cbs_I(struct w2c_primary* prim, u32 a1, f32 a2) { return w2c_engine0x2Esimd_0x5F_cbs_I(g_prim, a1, a2); }
void w2c_primary_0x5F_cbs_J(struct w2c_primary* prim, u32 a1) { w2c_engine0x2Esimd_0x5F_cbs_J(g_prim, a1); }
void w2c_primary_0x5F_cbs_K(struct w2c_primary* prim, u32 a1, u32 a2, f64 a3, f64 a4, f64 a5, u32 a6, u32 a7, u32 a8, f64 a9, f64 a10, f64 a11, f64 a12) { w2c_engine0x2Esimd_0x5F_cbs_K(g_prim, a1, a2, a3, a4, a5, a6, a7, a8, a9, a10, a11, a12); }
void w2c_primary_0x5F_cbs_L(struct w2c_primary* prim, u32 a1, u32 a2, u32 a3, u32 a4, u32 a5, u32 a6) { w2c_engine0x2Esimd_0x5F_cbs_L(g_prim, a1, a2, a3, a4, a5, a6); }
u32 w2c_primary_0x5F_cbs_M(struct w2c_primary* prim, u32 a1) { return w2c_engine0x2Esimd_0x5F_cbs_M(g_prim, a1); }
void w2c_primary_0x5F_cbs_N(struct w2c_primary* prim, u32 a1) { w2c_engine0x2Esimd_0x5F_cbs_N(g_prim, a1); }
void w2c_primary_0x5F_cbs_O(struct w2c_primary* prim, u32 a1, u32 a2, u32 a3, u32 a4) { w2c_engine0x2Esimd_0x5F_cbs_O(g_prim, a1, a2, a3, a4); }
void w2c_primary_0x5F_cbs_P(struct w2c_primary* prim, u32 a1, u32 a2, u32 a3, u32 a4, u32 a5) { w2c_engine0x2Esimd_0x5F_cbs_P(g_prim, a1, a2, a3, a4, a5); }
void w2c_primary_0x5F_cbs_Q(struct w2c_primary* prim, u32 a1) { w2c_engine0x2Esimd_0x5F_cbs_Q(g_prim, a1); }
void w2c_primary_0x5F_cbs_R(struct w2c_primary* prim, u32 a1, u64 a2, u64 a3, u64 a4, u64 a5) { w2c_engine0x2Esimd_0x5F_cbs_R(g_prim, a1, a2, a3, a4, a5); }
void w2c_primary_0x5F_cbs_S(struct w2c_primary* prim) { w2c_engine0x2Esimd_0x5F_cbs_S(g_prim); }
void w2c_primary_0x5F_cbs_T(struct w2c_primary* prim, u32 a1) { w2c_engine0x2Esimd_0x5F_cbs_T(g_prim, a1); }
void w2c_primary_0x5F_cbs_U(struct w2c_primary* prim, u32 a1) { w2c_engine0x2Esimd_0x5F_cbs_U(g_prim, a1); }
void w2c_primary_0x5F_cbs_V(struct w2c_primary* prim, u32 a1) { w2c_engine0x2Esimd_0x5F_cbs_V(g_prim, a1); }
void w2c_primary_0x5F_cbs_W(struct w2c_primary* prim, u32 a1, u32 a2) { w2c_engine0x2Esimd_0x5F_cbs_W(g_prim, a1, a2); }
u32 w2c_primary_0x5F_cbs_X(struct w2c_primary* prim, u32 a1, u32 a2, u32 a3, u32 a4, f64 a5, f64 a6) { return w2c_engine0x2Esimd_0x5F_cbs_X(g_prim, a1, a2, a3, a4, a5, a6); }
void w2c_primary_0x5F_cbs_Y(struct w2c_primary* prim, u32 a1) { w2c_engine0x2Esimd_0x5F_cbs_Y(g_prim, a1); }
void w2c_primary_0x5F_cbs_Z(struct w2c_primary* prim, u32 a1, u32 a2) { w2c_engine0x2Esimd_0x5F_cbs_Z(g_prim, a1, a2); }
u32 w2c_primary_0x5F_cbs_0x5F(struct w2c_primary* prim, u32 a1, u32 a2) { return w2c_engine0x2Esimd_0x5F_cbs_0x5F(g_prim, a1, a2); }
u32 w2c_primary_0x5F_cbs_aa(struct w2c_primary* prim, u32 a1, u32 a2) { return w2c_engine0x2Esimd_0x5F_cbs_aa(g_prim, a1, a2); }
void w2c_primary_0x5F_cbs_ba(struct w2c_primary* prim, u32 a1, u32 a2, u32 a3, u32 a4, u32 a5, f64 a6, u32 a7, u32 a8, u32 a9) { w2c_engine0x2Esimd_0x5F_cbs_ba(g_prim, a1, a2, a3, a4, a5, a6, a7, a8, a9); }
u32 w2c_primary_0x5F_cbs_c(struct w2c_primary* prim, u32 a1, u32 a2, u32 a3, u32 a4) { return w2c_engine0x2Esimd_0x5F_cbs_c(g_prim, a1, a2, a3, a4); }
u32 w2c_primary_0x5F_cbs_ca(struct w2c_primary* prim, u32 a1, u32 a2, u32 a3, u32 a4, u32 a5) { return w2c_engine0x2Esimd_0x5F_cbs_ca(g_prim, a1, a2, a3, a4, a5); }
void w2c_primary_0x5F_cbs_d(struct w2c_primary* prim, u32 a1, u32 a2) { w2c_engine0x2Esimd_0x5F_cbs_d(g_prim, a1, a2); }
u32 w2c_primary_0x5F_cbs_da(struct w2c_primary* prim, u32 a1) { return w2c_engine0x2Esimd_0x5F_cbs_da(g_prim, a1); }
void w2c_primary_0x5F_cbs_e(struct w2c_primary* prim, u32 a1, u32 a2, u32 a3) { w2c_engine0x2Esimd_0x5F_cbs_e(g_prim, a1, a2, a3); }
f64 w2c_primary_0x5F_cbs_ea(struct w2c_primary* prim, u32 a1, u32 a2, u32 a3, u32 a4, f64 a5) { return w2c_engine0x2Esimd_0x5F_cbs_ea(g_prim, a1, a2, a3, a4, a5); }
void w2c_primary_0x5F_cbs_f(struct w2c_primary* prim, u32 a1, u32 a2, u32 a3, u32 a4, u32 a5, u32 a6, u32 a7) { w2c_engine0x2Esimd_0x5F_cbs_f(g_prim, a1, a2, a3, a4, a5, a6, a7); }
void w2c_primary_0x5F_cbs_fa(struct w2c_primary* prim, u32 a1, u32 a2, u32 a3) { w2c_engine0x2Esimd_0x5F_cbs_fa(g_prim, a1, a2, a3); }
void w2c_primary_0x5F_cbs_g(struct w2c_primary* prim, u32 a1) { w2c_engine0x2Esimd_0x5F_cbs_g(g_prim, a1); }
u32 w2c_primary_0x5F_cbs_ga(struct w2c_primary* prim, u32 a1, u32 a2, u32 a3, u32 a4, u32 a5, u32 a6, u32 a7) { return w2c_engine0x2Esimd_0x5F_cbs_ga(g_prim, a1, a2, a3, a4, a5, a6, a7); }
f64 w2c_primary_0x5F_cbs_h(struct w2c_primary* prim, u32 a1, f64 a2, f64 a3, f64 a4, f64 a5, f64 a6) { return w2c_engine0x2Esimd_0x5F_cbs_h(g_prim, a1, a2, a3, a4, a5, a6); }
void w2c_primary_0x5F_cbs_ha(struct w2c_primary* prim, u32 a1, f64 a2, f64 a3, u32 a4, u32 a5, f32 a6) { w2c_engine0x2Esimd_0x5F_cbs_ha(g_prim, a1, a2, a3, a4, a5, a6); }
f64 w2c_primary_0x5F_cbs_i(struct w2c_primary* prim, u32 a1, u32 a2, u32 a3, u32 a4, u32 a5, u32 a6) { return w2c_engine0x2Esimd_0x5F_cbs_i(g_prim, a1, a2, a3, a4, a5, a6); }
void w2c_primary_0x5F_cbs_ia(struct w2c_primary* prim, u32 a1, u32 a2, u32 a3, u32 a4, u32 a5) { w2c_engine0x2Esimd_0x5F_cbs_ia(g_prim, a1, a2, a3, a4, a5); }
f32 w2c_primary_0x5F_cbs_j(struct w2c_primary* prim, u32 a1, u32 a2) { return w2c_engine0x2Esimd_0x5F_cbs_j(g_prim, a1, a2); }
void w2c_primary_0x5F_cbs_ja(struct w2c_primary* prim, u32 a1, u32 a2) { w2c_engine0x2Esimd_0x5F_cbs_ja(g_prim, a1, a2); }
u64 w2c_primary_0x5F_cbs_k(struct w2c_primary* prim, u32 a1, u32 a2, u32 a3, u32 a4) { return w2c_engine0x2Esimd_0x5F_cbs_k(g_prim, a1, a2, a3, a4); }
wasm_rt_externref_t w2c_primary_0x5F_cbs_ka(struct w2c_primary* prim, u32 a1, u32 a2) { return w2c_engine0x2Esimd_0x5F_cbs_ka(g_prim, a1, a2); }
f64 w2c_primary_0x5F_cbs_l(struct w2c_primary* prim, u32 a1, u32 a2, u32 a3, u32 a4) { return w2c_engine0x2Esimd_0x5F_cbs_l(g_prim, a1, a2, a3, a4); }
void w2c_primary_0x5F_cbs_la(struct w2c_primary* prim, u32 a1, wasm_rt_externref_t a2) { w2c_engine0x2Esimd_0x5F_cbs_la(g_prim, a1, a2); }
f64 w2c_primary_0x5F_cbs_m(struct w2c_primary* prim, u32 a1, f64 a2, f64 a3, f64 a4, u64 a5) { return w2c_engine0x2Esimd_0x5F_cbs_m(g_prim, a1, a2, a3, a4, a5); }
f64 w2c_primary_0x5F_cbs_n(struct w2c_primary* prim, u32 a1, f64 a2, f64 a3, f64 a4, u64 a5) { return w2c_engine0x2Esimd_0x5F_cbs_n(g_prim, a1, a2, a3, a4, a5); }
f64 w2c_primary_0x5F_cbs_o(struct w2c_primary* prim, u32 a1, f64 a2, f64 a3, f64 a4, u64 a5) { return w2c_engine0x2Esimd_0x5F_cbs_o(g_prim, a1, a2, a3, a4, a5); }
f64 w2c_primary_0x5F_cbs_p(struct w2c_primary* prim, u32 a1, f64 a2, f64 a3, f64 a4, u64 a5) { return w2c_engine0x2Esimd_0x5F_cbs_p(g_prim, a1, a2, a3, a4, a5); }
void w2c_primary_0x5F_cbs_q(struct w2c_primary* prim, u32 a1, u32 a2, u32 a3, u32 a4, u32 a5, u32 a6) { w2c_engine0x2Esimd_0x5F_cbs_q(g_prim, a1, a2, a3, a4, a5, a6); }
u32 w2c_primary_0x5F_cbs_r(struct w2c_primary* prim, u32 a1, u32 a2, u32 a3) { return w2c_engine0x2Esimd_0x5F_cbs_r(g_prim, a1, a2, a3); }
void w2c_primary_0x5F_cbs_s(struct w2c_primary* prim, u32 a1, u32 a2, u32 a3) { w2c_engine0x2Esimd_0x5F_cbs_s(g_prim, a1, a2, a3); }
void w2c_primary_0x5F_cbs_t(struct w2c_primary* prim, u32 a1, u32 a2, u32 a3, u32 a4, u32 a5) { w2c_engine0x2Esimd_0x5F_cbs_t(g_prim, a1, a2, a3, a4, a5); }
void w2c_primary_0x5F_cbs_u(struct w2c_primary* prim, u32 a1, u32 a2, u32 a3, u32 a4) { w2c_engine0x2Esimd_0x5F_cbs_u(g_prim, a1, a2, a3, a4); }
void w2c_primary_0x5F_cbs_v(struct w2c_primary* prim, u32 a1, u32 a2) { w2c_engine0x2Esimd_0x5F_cbs_v(g_prim, a1, a2); }
void w2c_primary_0x5F_cbs_w(struct w2c_primary* prim, u32 a1, u32 a2, u32 a3) { w2c_engine0x2Esimd_0x5F_cbs_w(g_prim, a1, a2, a3); }
u32 w2c_primary_0x5F_cbs_x(struct w2c_primary* prim, u32 a1, u32 a2, u32 a3, u32 a4, u32 a5) { return w2c_engine0x2Esimd_0x5F_cbs_x(g_prim, a1, a2, a3, a4, a5); }
void w2c_primary_0x5F_cbs_y(struct w2c_primary* prim, u32 a1) { w2c_engine0x2Esimd_0x5F_cbs_y(g_prim, a1); }
void w2c_primary_0x5F_cbs_z(struct w2c_primary* prim, u32 a1) { w2c_engine0x2Esimd_0x5F_cbs_z(g_prim, a1); }
