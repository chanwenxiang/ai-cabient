# check-shared-types-consistency 接线说明（补丁，未直接改根 package.json）

新增文件（已落盘）：

- `scripts/check-shared-types-consistency.mjs` —— shared-types 手写/生成双轨一致性门禁
  （R0 锚点 / R1 同名漂移登记册棘轮 / R2 关键字段 / R3 别名解析 / R4 生成别名浮出 /
  R5 dist 同步标记；已知漂移基线见脚本内 `KNOWN_DRIFT` / `KNOWN_NOT_SURFACED`，只许缩小）
- `scripts/check-shared-types-consistency.test.mjs` —— 配对负向夹具（纯判据注入，一向一违例）

## 根 package.json 补丁（须与上面两个文件同批落地）

1. `scripts` 新增一条（夹具在前、门禁在后）：

```json
"check:shared-types-consistency": "node scripts/check-shared-types-consistency.test.mjs && node scripts/check-shared-types-consistency.mjs"
```

2. `check:audit-gates:part2` 尾部追加（不要把聚合链合并成一行，Windows 命令长度上限）：

```text
 && pnpm check:shared-types-consistency
```

即 part2 现尾部 `... && pnpm check:alipay-shell-hygiene` 改为
`... && pnpm check:alipay-shell-hygiene && pnpm check:shared-types-consistency`。

## 注意事项

- ⚠️ 补丁未落之前，`check-audit-gates-wiring` 会因新 `check-*.mjs` 未接线而报红——
  这是预期行为（防门禁写了没人跑），不要为此把新门禁加进任何豁免登记册。
- R5 要求 `packages/shared-types/dist` 已构建（dist 被 gitignore，
  `check-shared-dist-fresh` 跳过本包）。CI/本地跑聚合门禁前须先 `pnpm build:packages`；
  若 CI 顺序是先门禁后构建，须把构建提前，否则本门禁按设计报红（不许跳过 dist 报绿）。
- 已知漂移只许缩小：修掉一处手写/生成字段漂移，须同批删 `KNOWN_DRIFT` 对应字段；
  新漂移不许直接登记进登记册了事（R2 关键字段登记了也会红）。

## 待跑验证（PC/DSH/Cursor/CI，Muse 不能在 PC 上跑）

```powershell
pnpm build:packages
node scripts/check-shared-types-consistency.test.mjs
node scripts/check-shared-types-consistency.mjs
pnpm check:audit-gates-wiring
pnpm check:audit-gates:part2
```
