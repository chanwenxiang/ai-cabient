#!/usr/bin/env node
/**
 * `check-mp-release-bundle.mjs` 的负向夹具（S8④：新门禁必须带能红的用例）。
 *
 * 这条门禁挡的是 2026-11-19 的线上事故：dev 构建与 release 构建**共用**
 * `dist/build/mp-weixin`，跑过 dev 之后从同一目录上传 ⇒ 线上 API 基址变成
 * `http://127.0.0.1:8080`，真机全站失败，而构建日志全绿。
 *
 * 夹具只喂内存材料（evaluateBundle 纯函数），不落盘、不 spawn 子进程
 * （Windows 下 Node 递归 spawn 同 exe 会 EBUSY）。
 *
 *   node scripts/check-mp-release-bundle.test.mjs
 */
import {
  AGGREGATE_BUNDLES,
  computeSourceHash,
  evaluateAggregate,
  evaluateBundle,
  evaluateStrayDirs
} from './check-mp-release-bundle.mjs';

const TAG = '[check-mp-release-bundle.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}

const RELEASE_MARKER = {
  kind: 'release',
  distDir: 'dist/build/mp-weixin',
  markedAt: '2026-11-19T04:00:00Z'
};
const DEV_MARKER = {
  kind: 'dev',
  distDir: 'dist/build/mp-weixin',
  markedAt: '2026-11-19T03:00:00Z'
};
const GOOD_CONFIG = { appid: 'wx6dacefb3671de630', setting: { urlCheck: true } };

function bundle(patch = {}) {
  return {
    hasMarker: true,
    marker: RELEASE_MARKER,
    files: [{ rel: 'common/vendor.js', src: 'var base="https://cabinet.example.com";' }],
    config: GOOD_CONFIG,
    ...patch
  };
}

// 1) 正常 release 包 ⇒ 绿
assert(evaluateBundle(bundle()).length === 0, '合格 release 包被误判');

// 2) dev 标记 ⇒ 红，且文案要点名「不是发布包」
{
  const f = evaluateBundle(bundle({ marker: DEV_MARKER }));
  assert(f.length > 0, 'dev 标记未判红');
  assert(
    f.some((x) => x.includes('不是发布包')),
    `应点名不是发布包：${f.join(' | ')}`
  );
}

// 3) 缺标记 ⇒ 红（防止有人删掉标记绕过）
{
  const f = evaluateBundle(bundle({ hasMarker: false, marker: null }));
  assert(
    f.some((x) => x.includes('.build-kind')),
    `缺标记未判红：${f.join(' | ')}`
  );
}

// 4) 标记损坏（JSON 解析失败，marker=null）⇒ 红
{
  const f = evaluateBundle(bundle({ hasMarker: true, marker: null }));
  assert(
    f.some((x) => x.includes('无法解析')),
    `标记损坏未判红：${f.join(' | ')}`
  );
}

// 5) 产物里有带 scheme 的回环基址 ⇒ 红
{
  const f = evaluateBundle(
    bundle({
      files: [
        {
          rel: 'common/vendor.js',
          src: 'var s="https://cabinet.example.com"; var d="http://127.0.0.1:8080";'
        }
      ]
    })
  );
  assert(
    f.some((x) => x.includes('回环')),
    `回环基址未判红：${f.join(' | ')}`
  );
}

// 6) 只有文案里的 localhost 字样（不带 scheme）⇒ 不许误判
{
  const f = evaluateBundle(
    bundle({
      files: [
        {
          rel: 'pages/index/index.js',
          src: 'text:"真机访问不了电脑的 localhost"; re=/localhost|127\\.0\\.0\\.1/;'
        }
      ]
    })
  );
  assert(f.length === 0, `文案里的 localhost 被误判：${f.join(' | ')}`);
}

// 7) urlCheck=false ⇒ 红
{
  const f = evaluateBundle(
    bundle({ config: { appid: 'wx6dacefb3671de630', setting: { urlCheck: false } } })
  );
  assert(
    f.some((x) => x.includes('urlCheck')),
    `urlCheck=false 未判红：${f.join(' | ')}`
  );
}

// 8) 试玩号 appid ⇒ 红
{
  const f = evaluateBundle(
    bundle({ config: { appid: 'touristappid', setting: { urlCheck: true } } })
  );
  assert(
    f.some((x) => x.includes('appid')),
    `touristappid 未判红：${f.join(' | ')}`
  );
}

// 9) 缺 project.config.json ⇒ 红
{
  const f = evaluateBundle(bundle({ config: null }));
  assert(
    f.some((x) => x.includes('project.config.json')),
    `缺 project.config.json 未判红：${f.join(' | ')}`
  );
}

// 10) 支付宝产物（mini.project.json + entries 标记）合格 ⇒ 绿
{
  const f = evaluateBundle({
    hasMarker: true,
    marker: {
      kind: 'release',
      distDir: 'dist/build/mp-alipay',
      markedAt: '2026-11-19T04:00:00Z'
    },
    files: [{ rel: 'common/vendor.js', src: 'var base="https://cabinet.example.com";' }],
    config: { appid: '2021007118617439', setting: { urlCheck: true } },
    appJson: { usePrivacyCheck: true },
    platform: 'alipay'
  });
  assert(f.length === 0, `合格支付宝 release 包被误判：${f.join(' | ')}`);
}

// 11) 支付宝试玩号 touristappid ⇒ 红
{
  const f = evaluateBundle({
    hasMarker: true,
    marker: { kind: 'release', distDir: 'dist/build/mp-alipay' },
    files: [],
    config: { appid: 'touristappid' },
    platform: 'alipay'
  });
  assert(
    f.some((x) => x.includes('appid')),
    `支付宝 touristappid 未判红：${f.join(' | ')}`
  );
}

// 12) 支付宝缺 mini.project.json ⇒ 红
{
  const f = evaluateBundle({
    hasMarker: true,
    marker: { kind: 'release', distDir: 'dist/build/mp-alipay' },
    files: [],
    config: null,
    platform: 'alipay'
  });
  assert(
    f.some((x) => x.includes('mini.project.json')),
    `缺 mini.project.json 未判红：${f.join(' | ')}`
  );
}

// 13) dist/build 残留旧包目录 ⇒ 红（2026-12-09：11-04 的 dev 包曾在目录里躺一个月）
{
  const f = evaluateStrayDirs(['mp-weixin', '.mp-weixin-old-1104']);
  assert(f.length > 0, '残留旧包未判红');
  assert(
    f.some((x) => x.includes('.mp-weixin-old-1104')),
    `应点名残留目录：${f.join(' | ')}`
  );
}

// 14) 只有 mp-weixin / mp-alipay ⇒ 绿
assert(evaluateStrayDirs(['mp-weixin']).length === 0, '干净目录被误判');
assert(evaluateStrayDirs(['mp-weixin', 'mp-alipay']).length === 0, '两端产物共存被误判');

// 15) demo 账号提示文案进 release 包 ⇒ 红（VITE_DEMO_* 误带指纹，2026-12-27 P1）
{
  const f = evaluateBundle(
    bundle({
      files: [{ rel: 'pages/login/login.js', src: 'hint="体验账号：13800000000 / 123456";' }]
    })
  );
  assert(
    f.some((x) => x.includes('VITE_DEMO')),
    `demo 提示未判红：${f.join(' | ')}`
  );
}

// 16) 无 demo 文案的正常包不误判
assert(
  evaluateBundle(bundle({ files: [{ rel: 'a.js', src: 'text="体验版功能说明";' }] })).length === 0,
  '普通体验文案被误判'
);

// 17) 支付宝 urlCheck=false / 缺 setting ⇒ 红（与微信同口径；此前支付宝分支不查，
//     release 包带关校验配置也全绿）。app_id 写法须被认作 appid，不误报 appid 无效。
{
  const f = evaluateBundle({
    hasMarker: true,
    marker: { kind: 'release', distDir: 'dist/build/mp-alipay' },
    files: [],
    config: { app_id: '2021007118617439', setting: { urlCheck: false } },
    platform: 'alipay'
  });
  assert(
    f.some((x) => x.includes('urlCheck')),
    `支付宝 urlCheck=false 未判红：${f.join(' | ')}`
  );
  assert(
    !f.some((x) => x.includes('appid 无效')),
    `app_id 写法被误报 appid 无效：${f.join(' | ')}`
  );
}

// 18) 支付宝 app.json 缺 usePrivacyCheck ⇒ 红（隐私功能不启用不得 release）
{
  const f = evaluateBundle({
    hasMarker: true,
    marker: { kind: 'release', distDir: 'dist/build/mp-alipay' },
    files: [],
    config: { appid: '2021007118617439', setting: { urlCheck: true } },
    appJson: {},
    platform: 'alipay'
  });
  assert(
    f.some((x) => x.includes('usePrivacyCheck')),
    `支付宝缺 usePrivacyCheck 未判红：${f.join(' | ')}`
  );
}

// 19) 产物过期：源码改动晚于构建标记 ⇒ 红，且点名过期文件（2026-12-29：
//     mp-weixin 停在 12-28 构建、源码已改到 12-29，旧判据仍绿）
{
  const f = evaluateBundle(
    bundle({
      newestSource: {
        rel: 'clients/consumer-mp/src/pages/mine/mine.vue',
        mtimeMs: Date.parse('2026-11-20T04:00:00Z')
      }
    })
  );
  assert(
    f.some((x) => x.includes('产物已过期') && x.includes('mine.vue')),
    '过期产物未判红：' + f.join(' | ')
  );
}

// 20) 源码改动早于（或宽限内晚于）标记 ⇒ 不误判
assert(
  evaluateBundle(
    bundle({
      newestSource: { rel: 'src/a.vue', mtimeMs: Date.parse('2026-11-19T03:59:00Z') }
    })
  ).length === 0,
  '新鲜产物被误判过期'
);
assert(
  evaluateBundle(
    bundle({
      newestSource: { rel: 'src/a.vue', mtimeMs: Date.parse('2026-11-19T04:00:00Z') + 500 }
    })
  ).length === 0,
  '宽限内的时间戳被误判过期'
);

// 21) release 标记缺 markedAt 且有源码材料 ⇒ 红（新鲜度不可证即 fail-closed）
{
  const f = evaluateBundle(
    bundle({
      marker: { kind: 'release', distDir: 'dist/build/mp-weixin' },
      newestSource: { rel: 'src/a.vue', mtimeMs: Date.parse('2026-11-19T03:00:00Z') }
    })
  );
  assert(
    f.some((x) => x.includes('markedAt')),
    '缺 markedAt 未判红：' + f.join(' | ')
  );
}

// 22) 聚合模式：全无跳过（CI），有一份在场缺任何一份即红，三端齐全绿
assert(evaluateAggregate([]).length === 0, '全无产物应跳过');
assert(evaluateAggregate(AGGREGATE_BUNDLES).length === 0, '三端齐全被误判');
for (const missing of AGGREGATE_BUNDLES) {
  const present = AGGREGATE_BUNDLES.filter((rel) => rel !== missing);
  const f = evaluateAggregate(present);
  assert(
    f.some((x) => x.includes(missing)),
    `缺 ${missing} 未判红：${f.join(' | ')}`
  );
}
assert(evaluateAggregate([AGGREGATE_BUNDLES[0]]).length > 0, '只在场一份未判红');

// 23) release 标记缺 markedAt 即使没传 newestSource 也红（新鲜度不可证）
{
  const f = evaluateBundle(
    bundle({ marker: { kind: 'release', distDir: 'dist/build/mp-weixin' } })
  );
  assert(
    f.some((x) => x.includes('markedAt')),
    '无 newestSource 时缺 markedAt 未判红：' + f.join(' | ')
  );
}

// 24) 内容哈希判新鲜度（2026-12-30：审计触碰 org-scope.ts 的 mtime、内容未变，
//     旧 mtime 判据两次把新鲜产物误判过期）：哈希一致时 mtime 再新也不红
{
  const f = evaluateBundle(
    bundle({
      marker: { ...RELEASE_MARKER, sourceHash: 'abc123' },
      sourceHash: 'abc123',
      newestSource: {
        rel: 'clients/merchant-mp/src/utils/org-scope.ts',
        mtimeMs: Date.parse('2026-12-30T04:56:41Z')
      }
    })
  );
  assert(f.length === 0, '内容未变仅 mtime 被触碰被误判过期：' + f.join(' | '));
}

// 25) 哈希不一致 ⇒ 红，哪怕源码 mtime 比标记还旧（内容改了回拨时间戳也挡不住）
{
  const f = evaluateBundle(
    bundle({
      marker: { ...RELEASE_MARKER, sourceHash: 'abc123' },
      sourceHash: 'def456',
      newestSource: { rel: 'src/a.vue', mtimeMs: Date.parse('2026-11-19T03:00:00Z') }
    })
  );
  assert(
    f.some((x) => x.includes('产物已过期') && x.includes('sourceHash')),
    '内容已改未判红：' + f.join(' | ')
  );
}

// 26) 标记带 sourceHash 但当前哈希算不出 ⇒ 红（新鲜度不可证 fail-closed）
{
  const f = evaluateBundle(
    bundle({ marker: { ...RELEASE_MARKER, sourceHash: 'abc123' }, sourceHash: null })
  );
  assert(
    f.some((x) => x.includes('无法计算当前源码哈希')),
    '哈希不可算未判红：' + f.join(' | ')
  );
}

// 27) computeSourceHash：同内容同哈希（与顺序无关）、改内容/改路径即变、空集合 null
{
  const a = computeSourceHash([
    { rel: 'src/a.ts', content: 'export const a = 1;' },
    { rel: 'src/b.ts', content: 'export const b = 2;' }
  ]);
  const reordered = computeSourceHash([
    { rel: 'src/b.ts', content: 'export const b = 2;' },
    { rel: 'src/a.ts', content: 'export const a = 1;' }
  ]);
  assert(a && a === reordered, '同内容不同顺序哈希不一致');
  assert(
    computeSourceHash([{ rel: 'src/a.ts', content: 'export const a = 2;' }]) !==
      computeSourceHash([{ rel: 'src/a.ts', content: 'export const a = 1;' }]),
    '改内容哈希未变'
  );
  assert(
    computeSourceHash([{ rel: 'src/c.ts', content: 'export const a = 1;' }]) !==
      computeSourceHash([{ rel: 'src/a.ts', content: 'export const a = 1;' }]),
    '改路径哈希未变'
  );
  assert(computeSourceHash([]) === null, '空集合应回 null');
}

// 28) 中危 60：appid 钉值 + artifactHash
{
  const wrong = evaluateBundle(
    bundle({
      config: { appid: 'wx0000000000000000', setting: { urlCheck: true } },
      expectedAppid: 'wx6dacefb3671de630'
    })
  );
  assert(
    wrong.some((x) => x.includes('appid 与预期不一致')),
    '错 appid 未判红'
  );
  const tampered = evaluateBundle(
    bundle({ marker: { ...RELEASE_MARKER, artifactHash: 'aaa' }, artifactHash: 'bbb' })
  );
  assert(
    tampered.some((x) => x.includes('artifactHash')),
    '产物被替换未判红'
  );
  const noHash = evaluateBundle(bundle({ artifactHash: 'bbb' }));
  assert(
    noHash.some((x) => x.includes('缺少 artifactHash')),
    '旧标记无 artifactHash 未判红'
  );
}

console.log(`${TAG} OK：${checks} 项断言全过`);
