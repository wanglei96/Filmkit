---
summary: 记忆库索引,活跃任务与最近快照指针
created: 2026-09-18 10:20
updated: 2026-12-03
status: active
---
# 记忆索引
> 唯一入口；细节见分层与快照。
## 活跃任务
- [2026-12-03] 徕卡一瞬 | 0.15.38 已出包，待安装实拍验收 | `project.md`、`docs/reports/leica-m9-native-dsp-20261203.md`
- [2026-11-27] 预设标定 | 待做 | `project.md`
- [2026-11-27] 边框水印 | 待做 | `project.md`
- [2026-11-27] AI 构图 | 待做 | `project.md`
- [2026-11-27] 预览效果 | 待做 | `project.md`
## 固定画质回归
- [2026-11-26] 用户指定的同 RAW 回归集：`test_temp/FILMKIT_20261119-110832.dng`（人像）、`FILMKIT_20261119-110846.dng`（室内绿植）、`FILMKIT_20261119-110904.dng`（室外＋建筑）、`FILMKIT_20261119-110936.dng`（鲜花）。可按改动选子集；灯泡只作高光/品红专项，清理保留四张原片。SHA-256 与复现入口：`tools/prepare-spektrafilm-regression-dng.py`。首轮四原片 Vulkan 回归及全链分析：`docs/reports/spektrafilm-vulkan-01456-20261126.md`。
## 下一步
- 徕卡一瞬先做 0.15.38 安装实拍及实时取景验收。低 ISO 维持常规影调，纹理不另调。
- 在 0.15 开发线上推进上述四项；性能专项已收尾，验收基线见 `project.md`。
- 保留四张 DNG、取景流畅度及 HDR 交付回归；旧画质待办与许可审计见项目层。
## 最近快照
- [2026-11-27 09:55] handoffs/性能收尾与0.15交接.memo.md — active
- [2026-11-24 20:55] handoffs/Spektrafilm提速与GPU交接.memo.md — absorbed
- [2026-11-19 21:15] handoffs/Spektrafilm落地与提速交接.memo.md — absorbed
- [2026-11-18 21:38] handoffs/彩边前置与Filmic V7定案.memo.md — absorbed
- [2026-11-17 20:08] handoffs/长帧保护交付与灯边紫边追因.memo.md — absorbed
