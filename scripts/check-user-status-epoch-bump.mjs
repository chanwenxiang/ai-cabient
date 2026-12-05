#!/usr/bin/env node
/**
 * 门禁：改 `user_info.status` 的方法必须同时 bump 该用户的会话纪元。
 *
 * 背景（P1-10 尾巴）：`AuthInterceptor` 的校验入口**不查账号状态** —— `status=INACTIVE/DELETED`
 * 只在登录与刷新时校验。所以「封禁已登录用户」要生效，只能靠**状态变更入口自己**把会话纪元 +1，
 * 让 `JwtService.assertUserEpoch` 在下一个请求就拒掉旧 token。
 *
 * 这是一条**约定型防线**：只要有一个入口忘了 bump，封禁就不生效、而且没有人会发现
 * （登录时校验拦得住新登录，拦不住已经发出去的 token）。
 *
 * 2026-12-05 实测：`user_info.status` 的写入点只有两处 ——
 * `AccountService.deleteOwnAccount`（注销）与 `MerchantTeamAdminService.doDisableTeamUser`（停用），
 * 两处都已 bump。本门禁钉的是**未来新增入口不许漏**。
 *
 * 判据：出现 `UserInfo::getStatus`（wrapper set）或对 UserInfo 实体 `setStatus(...)` 的方法，
 * 其方法体内必须出现 `bumpUserEpoch`（含 `bumpUserEpochQuietly`）。
 *
 * 为什么不做「拦截器每请求查 DB」：那要每请求一次 `user_info` 查询，还得为高可用加本地缓存
 * （又多一层 TTL 窗口）；而 epoch 比对已经跑在 `validateAndGetPrincipal` 上，
 * bump 生效即 401，再查一次 DB 是重复劳动。
 *
 * 用法：
 *   node scripts/check-user-status-epoch-bump.mjs
 *   node scripts/check-user-status-epoch-bump.mjs --self-test
 */
import { readFileSync, readdirSync, statSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const TAG = '[check-user-status-epoch-bump]';
const ROOT = join(dirname(fileURLToPath(import.meta.url)), '..');
const SRC = join(ROOT, 'services/trade-service/src/main/java');

/** 掩掉 Java 注释（保留字符串字面量），避免注释里的示例骗过判据。 */
function maskComments(src) {
  const out = src.replace(/\/\*[\s\S]*?\*\//g, (m) => m.replace(/[^\n]/g, ' '));
  return out
    .split('\n')
    .map((line) => {
      const i = line.indexOf('//');
      return i < 0 ? line : line.slice(0, i) + ' '.repeat(line.length - i);
    })
    .join('\n');
}

function javaFiles(dir, acc = []) {
  for (const name of readdirSync(dir)) {
    const p = join(dir, name);
    if (statSync(p).isDirectory()) javaFiles(p, acc);
    else if (name.endsWith('.java')) acc.push(p);
  }
  return acc;
}

/**
 * 判据：对每个「改 UserInfo.status」的方法，其方法体内必须出现 bumpUserEpoch。
 *
 * <p>方法归属用「访问修饰符开头 + 方法名(」识别，**不做大括号配平** ——
 * 前者在 check-member-total-spent-dual-write 里验证过；后者在多层嵌套时容易切早/切晚。
 * 这里改为「从方法声明行往后取 2500 字符窗口」（方法体普遍不超过这个长度，
 * 超长的说明该拆分而不是靠门禁迁就）。
 */
export function checkSource(relPath, src) {
  const masked = maskComments(src);
  const lines = masked.split('\n');
  const problems = [];

  // ① wrapper 形态：set(UserInfo::getStatus, "X") —— 天然精确
  const WRAPPER_RE = /UserInfo::getStatus\s*,\s*"/;
  // ② 实体形态：仅当受体变量在本方法里被**显式声明为 UserInfo** 才算
  //    （早期版本只看「同文件出现 UserInfo」，把 item/ld/body 等别的实体 setStatus 全误报）
  const ENTITY_DECL_RE = /UserInfo\s+(\w+)\s*=/g;

  const methodAt = new Map();
  let current = null;
  for (let i = 0; i < lines.length; i++) {
    const decl =
      /^\s{4}(?:public|private|protected)\s+(?:static\s+)?(?:final\s+)?[\w<>[\],\s.?]+\s+(\w+)\s*\(/.exec(
        lines[i]
      );
    if (decl) current = { name: decl[1], start: i };
    if (current) methodAt.set(i, current);
  }

  for (let i = 0; i < lines.length; i++) {
    const m = methodAt.get(i);
    if (!m) continue; // 字段初始化等非方法上下文
    const window = lines.slice(m.start, m.start + 2500).join('\n');

    // 该方法里被声明为 UserInfo 的变量名；排除「新建实体」（new UserInfo() + insert）
    // —— 新账号不可能持有已发出的 token，给它 bump 没有意义（OpsAdminBootstrapService 的
    // ensureInitialAdmin 就是这种：建初始超管时 setStatus("ACTIVE")，属初始化不是状态变更）。
    const freshVars = new Set();
    for (const d of window.matchAll(/UserInfo\s+(\w+)\s*=\s*new\s+UserInfo\s*\(/g)) {
      freshVars.add(d[1]);
    }
    const userVars = new Set();
    for (const d of window.matchAll(ENTITY_DECL_RE)) {
      if (!freshVars.has(d[1])) userVars.add(d[1]);
    }

    const hitsWrapper = WRAPPER_RE.test(lines[i]);
    const hitsEntity =
      userVars.size > 0 &&
      [...userVars].some((v) =>
        new RegExp(
          `(?<![A-Za-z0-9_.])${v}\\.setStatus\\s*\\(\\s*"(?:ACTIVE|INACTIVE|DELETED|FROZEN)"`
        ).test(lines[i])
      );
    if (!hitsWrapper && !hitsEntity) continue;
    if (/bumpUserEpoch/.test(window)) continue;
    problems.push(
      `${relPath}:${i + 1} 方法 ${m.name}() 改了 user_info.status 却没 bump 会话纪元 —— ` +
        `封禁/注销对**已登录**用户不生效（旧 token 仍可用到过期）。` +
        `判据：同一方法内调 sessionRevocationService.bumpUserEpoch(userId)`
    );
  }
  return problems;
}

export function check(files) {
  const problems = [];
  for (const { relPath, src } of files) problems.push(...checkSource(relPath, src));
  return problems;
}

function selfTest() {
  const ok = `
@Service
public class Demo {
    private SessionRevocationService sessionRevocationService;

    @Transactional
    public void disable(Long userId) {
        UserInfo target = repo.findById(userId).orElseThrow();
        target.setStatus("INACTIVE");
        repo.save(target);
        sessionRevocationService.bumpUserEpochQuietly(userId);
    }
}
`;
  const bad = `
@Service
public class Demo {
    @Transactional
    public void disable(Long userId) {
        UserInfo target = repo.findById(userId).orElseThrow();
        target.setStatus("INACTIVE");
        repo.save(target);
    }
}
`;
  const wrapperBad = `
@Service
public class Demo {
    @Transactional
    public void wipe(Long userId) {
        userInfoRepository.update(null, Wrappers.<UserInfo>lambdaUpdate()
                .eq(UserInfo::getUserId, userId)
                .set(UserInfo::getStatus, "DELETED"));
    }
}
`;
  const cases = [
    ['合规：setStatus + bump', [['A.java', ok]], 0],
    ['注入：setStatus 无 bump', [['A.java', bad]], 1],
    ['注入：wrapper 改 status 无 bump', [['A.java', wrapperBad]], 1]
  ];
  let failed = 0;
  for (const [name, files, expect] of cases) {
    const p = check(files.map(([relPath, src]) => ({ relPath, src })));
    const okc = p.length === expect;
    if (!okc) failed++;
    console.log(
      `${okc ? '✓' : '✗'} ${name} —— 期望 ${expect} 条，实得 ${p.length} 条` +
        (p.length ? `\n    ${p[0].slice(0, 160)}` : '')
    );
  }
  if (failed) {
    console.error(`${TAG} self-test 失败：${failed} 例不符`);
    process.exit(1);
  }
  console.log(`${TAG} self-test 通过（${cases.length} 例）`);
}

if (process.argv.includes('--self-test')) {
  selfTest();
  process.exit(0);
}

const files = javaFiles(SRC).map((abs) => ({
  relPath: abs.slice(ROOT.length + 1).replace(/\\/g, '/'),
  src: readFileSync(abs, 'utf8')
}));
const problems = check(files);
if (problems.length) {
  console.error(`${TAG} 发现 ${problems.length} 处「改状态不 bump 纪元」：`);
  for (const p of problems) console.error(`  - ${p}`);
  process.exit(1);
}
console.log(`${TAG} OK：所有改 user_info.status 的方法都已 bump 会话纪元`);
