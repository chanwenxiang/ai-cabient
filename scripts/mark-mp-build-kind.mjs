#!/usr/bin/env node
/**
 * 给小程序构建产物打「这是哪种包」的标记，供 check-mp-release-bundle.mjs 判真伪。
 *
 * 为什么需要：`build:mp-weixin`（release）与 `build:mp-weixin:dev`（--mode development）
 * **输出到同一个目录** `dist/build/mp-weixin`。跑过 dev 构建之后，同一目录里躺着的
 * 就是 API 基址为 `http://127.0.0.1:8080` 的 dev 包；此时从该目录上传，线上版就会
 * 把所有请求打到回环地址（2026-11-19 线上事故的成因）。
 *
 * 落点刻意放在 `dist/build/.build-kind`（mp-weixin 的**上一级**）：那里不会被微信
 * 打包上传，不会产生「无依赖文件未打包」之类的噪音。
 *
 * 用法：node scripts/mark-mp-build-kind.mjs <dev|release> <distDir>
 *   distDir 形如 `dist/build/mp-weixin`（相对当前包目录）。
 */
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { basename, dirname, join, resolve } from 'node:path';
import {
  collectSourceFiles,
  computeArtifactHash,
  computeSourceHash
} from './check-mp-release-bundle.mjs';

// release 标记同时登记源码内容哈希（sourceHash），供 check-mp-release-bundle
// 按内容判产物新鲜度：只比 mtime 时，审计/预检触碰源码时间戳（内容未变）
// 会把新鲜产物误判过期（2026-12-30 org-scope.ts 两次假红）。源码集合定义
// 与门禁共用 collectSourceFiles，口径不得分叉。dev 包不判新鲜度，不算哈希。

const TAG = '[mark-mp-build-kind]';
const [kind, distDir] = process.argv.slice(2);

if (kind !== 'dev' && kind !== 'release') {
  console.error(`${TAG} 用法：node scripts/mark-mp-build-kind.mjs <dev|release> <distDir>`);
  process.exit(2);
}
if (!distDir) {
  console.error(`${TAG} 缺少 distDir（如 dist/build/mp-weixin）`);
  process.exit(2);
}

const target = resolve(process.cwd(), dirname(distDir));
mkdirSync(target, { recursive: true });
const file = join(target, '.build-kind');
const key = basename(distDir);

/**
 * 一个 `dist/build/.build-kind` 同时登记该包目录下的多个产物（mp-weixin / mp-alipay）：
 * 旧的单条格式只记「最后一次构建」，微信端标记会被支付宝端构建覆盖（2026-12-09 复审）。
 * 这里改成 entries 映射，并把旧格式自动迁移进来。
 */
let entries = {};
if (existsSync(file)) {
  try {
    const prev = JSON.parse(readFileSync(file, 'utf8'));
    if (prev && typeof prev === 'object') {
      if (prev.entries && typeof prev.entries === 'object') {
        entries = { ...prev.entries };
      } else if (prev.kind && prev.distDir) {
        entries[basename(prev.distDir)] = prev;
      }
    }
  } catch {
    /* 损坏的旧标记直接覆盖 */
  }
}

entries[key] = { kind, distDir, markedAt: new Date().toISOString() };
if (kind === 'release') {
  const sourceHash = computeSourceHash(collectSourceFiles(resolve(process.cwd(), distDir)));
  if (!sourceHash) {
    console.error(`${TAG} 无法计算源码哈希（源码集合为空），拒绝写 release 标记`);
    process.exit(1);
  }
  entries[key].sourceHash = sourceHash;
  const artifactHash = computeArtifactHash(resolve(process.cwd(), distDir));
  if (!artifactHash) {
    console.error(`${TAG} 无法计算产物哈希（产物目录为空），拒绝写 release 标记`);
    process.exit(1);
  }
  entries[key].artifactHash = artifactHash;
}
writeFileSync(file, JSON.stringify({ entries }, null, 2) + '\n', 'utf8');
console.log(`${TAG} ${kind} -> ${file}（${key}）`);
