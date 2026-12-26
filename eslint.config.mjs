import prettier from 'eslint-config-prettier';
import vue from 'eslint-plugin-vue';
import globals from 'globals';
import tseslint from 'typescript-eslint';
import local from './tools/eslint-plugin-local/index.mjs';

/**
 * 前端统一 ESLint（flat config）：
 * - TypeScript 推荐规则 + Vue 基础规则（essential）
 * - prettier 作为格式来源（由 `pnpm format` 统一排版）
 * - 类型层面交给 vue-tsc / tsc，ESLint 不再重复检查 no-undef
 * - 订单域禁止硬编码 order_status 中文（走 shared-dict）
 */
export default tseslint.config(
  {
    ignores: [
      '**/.cursor/**',
      // 本机 DSH 工具 skills 同步生成目录（gitignored，不入库，源文件在 .cursor/skills 与 .dsh-src）
      '**/.dsh/**',
      // AI 工具本地 worktree（如 .qoder/worktrees/*，内含检出副本与构建产物，不入库）
      '**/.qoder/**',
      // git worktree 检出副本（本机多分支并行用；CI 不存在，扫描它只会把历史分支报成本轮缺陷）
      '**/.worktrees/**',
      '**/node_modules/**',
      '**/dist/**',
      '**/bin/**',
      'services/trade-service/src/main/resources/static/**',
      '**/output/**',
      '**/target/**',
      '**/package-lock.json',
      'pnpm-lock.yaml',
      'packages/shared-types/src/generated/**',
      // UAT 留证/一次性脚本与 JMeter HTML 报告（含第三方 bower），不进 CI lint 门禁
      'docs/uat-screenshots/**',
      '**/jmeter-order-read/report/**',
      '.tmp/**'
    ]
  },
  ...tseslint.configs.recommended,
  ...vue.configs['flat/essential'],
  prettier,
  {
    files: ['**/*.{ts,vue}'],
    languageOptions: {
      parserOptions: {
        parser: tseslint.parser,
        extraFileExtensions: ['.vue']
      }
    },
    rules: {
      'no-undef': 'off',
      '@typescript-eslint/no-explicit-any': 'off',
      '@typescript-eslint/no-unused-vars': [
        'warn',
        { argsIgnorePattern: '^_', varsIgnorePattern: '^_' }
      ],
      'no-empty': ['error', { allowEmptyCatch: true }],
      'vue/multi-word-component-names': 'off',
      // 第13轮：原为 off 且无任何 XSS 门禁兜底；公告等富文本面实测走纯文本插值，
      // 无合法 v-html 用途，改 error 与 check-unsafe-html-sql-injection 双钉。
      'vue/no-v-html': 'error',
      'no-eval': 'error',
      'no-new-func': 'error',
      'no-implied-eval': 'error',
      'vue/require-default-prop': 'off',
      'vue/attributes-order': 'off'
    }
  },
  {
    // 状态文案：订单/公告/异常/退款/小程序争议 + admin 启用/在线等高频域
    files: [
      'clients/admin-vue/src/views/orders/**/*.{vue,ts}',
      'clients/admin-vue/src/views/announcements/**/*.{vue,ts}',
      'clients/admin-vue/src/views/exceptions/**/*.{vue,ts}',
      'clients/admin-vue/src/views/finance/BalanceRefundView.vue',
      'clients/admin-vue/src/api/client.ts',
      'clients/admin-vue/src/views/system/**/*.{vue,ts}',
      'clients/admin-vue/src/views/devices/**/*.{vue,ts}',
      'clients/admin-vue/src/views/growth/**/*.{vue,ts}',
      'clients/admin-vue/src/views/promotions/**/*.{vue,ts}',
      'clients/admin-vue/src/views/warehouse/**/*.{vue,ts}',
      'clients/admin-vue/src/views/replenishment/**/*.{vue,ts}',
      'clients/admin-vue/src/views/dashboard/**/*.{vue,ts}',
      'clients/*/src/pages/orders/**/*.{vue,ts}',
      'clients/*/src/pages/order-detail/**/*.{vue,ts}',
      'clients/*/src/pages/dispute*/**/*.{vue,ts}',
      'clients/*/src/utils/dispute-copy.ts'
    ],
    plugins: { local },
    rules: {
      'local/no-hardcoded-status-label': 'error',
      '@typescript-eslint/no-explicit-any': 'warn'
    }
  },
  {
    files: ['clients/admin-vue/src/**/*.{vue,ts}'],
    plugins: { local },
    rules: {
      'local/no-col-text-align-center': 'error'
    }
  },
  {
    files: ['scripts/**/*.mjs'],
    languageOptions: {
      globals: { ...globals.node }
    },
    rules: {
      // 与 ts/vue 块同口径：未用变量 warn + ^_ 豁免。否则 .mjs 落入 recommended 的
      // error 级无豁免——2026-11-13 推送预检实测：S14 收口批的 14 处脚手架变量
      // （含 exports 上预留的消费点参数）会整体阻塞 CI lint。
      '@typescript-eslint/no-unused-vars': [
        'warn',
        { argsIgnorePattern: '^_', varsIgnorePattern: '^_' }
      ]
    }
  },
  {
    // Playwright UAT 脚本：允许 `ok ? pass++ : fail++` 等计数写法
    files: ['clients/**/tests/**/*.mjs'],
    languageOptions: {
      globals: { ...globals.node }
    },
    rules: {
      '@typescript-eslint/no-unused-expressions': 'off',
      'no-unused-expressions': 'off',
      '@typescript-eslint/no-unused-vars': [
        'warn',
        { argsIgnorePattern: '^_', varsIgnorePattern: '^_' }
      ]
    }
  },
  {
    // 少量遗留 CJS/Node 脚本：允许 require
    files: ['**/*.cjs', 'scripts/**/*.js'],
    rules: {
      '@typescript-eslint/no-require-imports': 'off'
    }
  }
);
