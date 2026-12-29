# alipay-mp-shell — 支付宝壳小程序（已弃用，勿发布）

> 🔴 **已弃用（2026-12-29 用户口径：支付宝壳小程序不用了）。**
> 本目录**不是发布物、不是审核载体、不是守约页容器**，不得再用支付宝开发者工具
> 打开提交审核/上传/发布，也不得把真实端发布顺序绑在它身上。
> 消费者支付宝端唯一发布路径是 `clients/consumer-mp` 的 mp-alipay 构建
> （见 `docs/ALIPAY_MINI_APP_LAUNCH.md`）。
> 文件暂保留仅为残留清理待确认（删除需用户确认，本轮不删）；
> 残留门禁 `check:alipay-shell-gate` / `check:alipay-shell-hygiene` 保留的原因是
> 防残留文件被悄悄改活（接网络/落凭证/死绑定/微信字样），不是因为它还要上线。
> 后续建议：用户确认后整目录删除，并同步移除两道残留门禁。
> （同 appid 拦截已于 A-4 确认后移除，见下。）

## 残留文件（待确认删除）

- `app.js` / `app.json` / `app.acss` / `mini.project.json` / `package.json`
- `pages/orders/`（orders.axml/.js/.json/.acss）：静态说明占位页，未接真实订单
- `pages/about/`（about.axml/.js/.json/.acss）：静态服务说明页
- 客服电话仅作号码展示，**无点击拨打绑定**（A-3 死绑定已去除；弃用口径下不补拨号函数）

## 历史背景（仅供追溯，勿按此操作）

本壳原为芝麻先享审核载体 + 守约页容器，订单页为占位态（无假订单、无网络调用）。
该用途已随用户「壳不用了」口径终止；芝麻先享/支付宝免密当前仍暂未开通，
真实端文案以 `pages/verify/verify.vue` 与 `pages.json` 的「支付宝免密暂未开通」为准。

## appid 口径（A-4，已确认）

- 2026-12-29 用户确认：`2021007118617439` 是消费者真实端 mp-alipay 的 appid
  （公开标识），已写入 `clients/consumer-mp/src/manifest.json`，注入脚本
  `scripts/inject-alipay-mp-env.mjs` 未配 env 时回落该值。
- `mini.project.json` 里的 app_id 是历史共用残留；壳不用了，真实端 release
  覆盖壳线上版本为预期，**不再要求 ACK、不再被同 appid 拦截**。
- 残留待办仅剩：确认后整目录删除本壳，并同步移除两道残留门禁。删除前勿发布本目录。
