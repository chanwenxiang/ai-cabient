#!/usr/bin/env node
/**
 * `check-mp-dead-emits.mjs` 的负向用例（防恒真 / 恒假）。
 *
 *   node scripts/check-mp-dead-emits.test.mjs
 */
import {
  MIN_DECLARED,
  evaluate,
  normEvent,
  parseBoundNames,
  parseDeclaredEmits,
  parseEmittedNames
} from './check-mp-dead-emits.mjs';

const TAG = '[check-mp-dead-emits.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}

// 1) normEvent：camel / kebab / update: 三种形态必须归一
{
  assert(normEvent('openCart') === 'open-cart', 'camelCase 应归一为 kebab-case');
  assert(normEvent('open-cart') === 'open-cart', 'kebab-case 应保持不变');
  assert(
    normEvent('update:landingError') === normEvent('update:landing-error'),
    'update: 事件两种写法必须等价（本仓正是此形态）'
  );
}

// 2) parseDeclaredEmits：三种声明形态都要解析出来
{
  const inline = 'const emit = defineEmits<{ close: []; settle: [] }>();';
  assert(parseDeclaredEmits(inline).sort().join(',') === 'close,settle', '内联对象形态必须解析');

  const multi = [
    'const emit = defineEmits<{',
    '  scan: [];',
    "  'update:landingError': [value: string];",
    '}>();'
  ].join('\n');
  const got = parseDeclaredEmits(multi).sort().join(',');
  assert(got === 'scan,update:landingError', `多行 + 带引号键必须解析，实得 ${got}`);

  const sig = "const emit = defineEmits<{ (e: 'done'): void }>();";
  assert(parseDeclaredEmits(sig).join(',') === 'done', '调用签名形态必须解析');
}

// 3) parseDeclaredEmits：payload 里的类型键不得被当成事件名
{
  const src = "const emit = defineEmits<{ 'update:x': [value: string]; y: [boolean] }>();";
  const got = parseDeclaredEmits(src).sort().join(',');
  assert(got === 'update:x,y', `payload 内的 value: 不得被当成事件名，实得 ${got}`);
}

// 4) parseEmittedNames：emit / $emit 两种调用
{
  const src = "emit('cancel');\n$emit('openCart');\nemit(`done`);";
  const got = parseEmittedNames(src).sort().join(',');
  assert(got === 'cancel,done,openCart', `emit 与 $emit 都要抓到，实得 ${got}`);
}

// 5) parseBoundNames：@x / v-on:x / v-model:arg / v-model 无参
{
  const tpl = [
    '<template>',
    '  <A @close="f" />',
    '  <B v-on:settle="g" />',
    '  <C v-model:landing-error="h" />',
    '  <D v-model="k" />',
    '</template>'
  ].join('\n');
  const got = new Set(parseBoundNames(tpl));
  assert(got.has('close'), '@x 必须抓到');
  assert(got.has('settle'), 'v-on:x 必须抓到');
  assert(got.has('update:landing-error'), 'v-model:arg 必须折算成 update:arg 绑定');
  assert(got.has('update:modelValue'), '无参 v-model 必须折算成 update:modelValue');
}

// 6) parseBoundNames：只扫 template —— CSS 的 @media 不得污染绑定集合
{
  const vue =
    '<template>\n  <A @close="f" />\n</template>\n<style>\n@media (max-width: 100px) {}\n</style>';
  const got = parseBoundNames(vue);
  assert(got.includes('close'), 'template 内的绑定必须抓到');
  assert(!got.includes('media'), 'CSS 的 @media 不得被当成事件绑定');
}

// 7) parseBoundNames：模板注释里的 @x 不得算绑定（§23 留痕注释正是此形态）
{
  const vue =
    '<template>\n  <!-- 首页却仍绑着 @refresh / @need-help ⇒ 死绑定，已删除 -->\n  <A />\n</template>';
  const got = parseBoundNames(vue);
  assert(!got.includes('refresh') && !got.includes('need-help'), '注释里的 @x 不得算绑定');
}

// 8) evaluate：R1 死 emit（声明了但组件内零 emit）—— §23 原型
{
  const { problems } = evaluate({
    components: [{ file: 'HomeCartBar.vue', declared: ['refresh'], emitted: [] }],
    boundNorm: new Set(['refresh']),
    minDeclared: 1
  });
  assert(
    problems.some((p) => p.includes('R1') && p.includes('refresh')),
    '声明了但从不 emit 必须报 R1（即使外部有绑定）'
  );
}

// 9) evaluate：R2 死绑定
{
  const { problems } = evaluate({
    components: [{ file: 'X.vue', declared: ['foo'], emitted: ['foo'] }],
    boundNorm: new Set(),
    minDeclared: 1
  });
  assert(
    problems.some((p) => p.includes('R2')),
    '声明 + emit 但零绑定必须报 R2'
  );
}

// 10) evaluate：kebab 绑定必须与 camel 声明匹配（不得误报）
{
  const { problems } = evaluate({
    components: [{ file: 'HomeCartBar.vue', declared: ['openCart'], emitted: ['openCart'] }],
    boundNorm: new Set(['open-cart']),
    minDeclared: 1
  });
  assert(problems.length === 0, `camel 声明 + kebab 绑定不得误报，实得 ${problems.join(' | ')}`);
}

// 11) evaluate：update: 事件的 v-model 绑定必须匹配
{
  const { problems } = evaluate({
    components: [
      {
        file: 'HomeLanding.vue',
        declared: ['update:landingError'],
        emitted: ['update:landingError']
      }
    ],
    boundNorm: new Set(['update:landing-error']),
    minDeclared: 1
  });
  assert(problems.length === 0, 'v-model 折算出的 update 绑定必须与声明匹配');
}

// 12) evaluate：R3 锚点不足必须报（防「正则失效 → 扫到 0 条 → 恒绿」）
{
  const { problems } = evaluate({
    components: [],
    boundNorm: new Set(),
    minDeclared: 20
  });
  assert(
    problems.some((p) => p.includes('R3')),
    '声明数为 0 必须报 R3 锚点'
  );
}

// 13) 锚点常量不得被悄悄改小
{
  assert(MIN_DECLARED >= 20, `锚点下限不得低于 20（实测 41），当前 ${MIN_DECLARED}`);
}

console.log(`${TAG} OK：${checks} 项断言全过`);
