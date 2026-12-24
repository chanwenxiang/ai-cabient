#!/usr/bin/env node
/** 配对测试：check-env-passthrough 解析与判据（负向注入形态）。 */
import { parseVarRefs, buildManifest, judgePassthrough } from './check-env-passthrough.mjs';

let failed = 0;
const refs = parseVarRefs(
  'a: ${REQ:?need}\nb: ${OPT:-x}\nc: ${PLAIN}\n# ${COMMENTED}\nd: $$ESCAPED'
);
if (
  !refs.get('REQ')?.has('required') ||
  !refs.get('OPT')?.has('default') ||
  !refs.get('PLAIN')?.has('plain')
) {
  failed++;
  console.error('✗ parseVarRefs kind 判定不对');
}
if (refs.has('COMMENTED') || refs.has('ESCAPED')) {
  failed++;
  console.error('✗ parseVarRefs 未跳过注释/$$ 转义');
}
const big = [
  { name: 'docker-compose.production.yml', src: 'a: ${REQ:?need}' },
  {
    name: 'docker-compose.yml',
    src: Array.from({ length: 60 }, (_, i) => `v${i}: \${V${i}:-x}`).join('\n')
  }
];
if (
  judgePassthrough({ files: big, manifest: buildManifest(big), templateKeys: new Set(['REQ']) })
    .length
) {
  failed++;
  console.error('✗ 合规对照被误报');
}
if (
  !judgePassthrough({ files: big, manifest: buildManifest(big), templateKeys: new Set() }).length
) {
  failed++;
  console.error('✗ 必填未登记未判红');
}
const drifted = [...big, { name: 'docker-compose.x.yml', src: 'z: ${NEW_VAR:-1}' }];
if (
  !judgePassthrough({
    files: drifted,
    manifest: buildManifest(big),
    templateKeys: new Set(['REQ'])
  }).length
) {
  failed++;
  console.error('✗ 清单漂移未判红');
}
if (failed) process.exit(1);
console.log('check-env-passthrough.test: 全部判对');
