#!/usr/bin/env node
/** 配对测试：check-compose-image-digests 判据（负向注入形态）。 */
import { judgeDigests, parseImages } from './check-compose-image-digests.mjs';

const pin = 'redis:7-alpine@sha256:' + 'b'.repeat(64);
let failed = 0;
function expect(name, input, expectBad) {
  const { bad } = judgeDigests(input);
  if (bad.length > 0 !== expectBad) {
    failed++;
    console.error(`✗ ${name}：${bad.join('; ')}`);
  }
}
expect('全钉版绿', { files: [{ name: 'a.yml', src: `image: ${pin}` }], allowlist: [] }, false);
expect(
  '未钉未登记红',
  { files: [{ name: 'a.yml', src: 'image: mysql:8.0' }], allowlist: [] },
  true
);
expect(
  '未钉已登记绿',
  {
    files: [{ name: 'a.yml', src: 'image: mysql:8.0' }],
    allowlist: [{ image: 'mysql:8.0', reason: 'x' }]
  },
  false
);
expect(
  '过期豁免红',
  {
    files: [{ name: 'a.yml', src: `image: ${pin}` }],
    allowlist: [{ image: 'mysql:8.0', reason: 'x' }]
  },
  true
);
if (parseImages('# image: foo\n  image: bar:1 # comment')[0]?.ref !== 'bar:1') {
  failed++;
  console.error('✗ parseImages 注释行/行尾注释处理不对');
}
if (failed) process.exit(1);
console.log('check-compose-image-digests.test: 全部判对');
