import { defineConfig, loadEnv } from 'vite';
import vue from '@vitejs/plugin-vue';
import Components from 'unplugin-vue-components/vite';
import { ElementPlusResolver } from 'unplugin-vue-components/resolvers';
import path from 'path';
import { fileURLToPath } from 'url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const OUT_DIR = path.resolve(
  __dirname,
  '../../services/trade-service/src/main/resources/static/admin'
);

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, __dirname, '');
  return {
    plugins: [
      vue(),
      // Element Plus 按需引入：模板组件及其样式自动导入，配合 base.css 与程序化组件样式
      Components({
        resolvers: [ElementPlusResolver()],
        dts: false
      })
    ],
    base: '/admin/',
    resolve: {
      alias: {
        '@': path.resolve(__dirname, 'src'),
        // 业务代码走响应式包装；dict-runtime / 包装内部走 core，避免循环依赖
        '@aicabinet/shared-dict': path.resolve(__dirname, 'src/utils/shared-dict-reactive.ts'),
        '@aicabinet/shared-dict-core': path.resolve(
          __dirname,
          '../../packages/shared-dict/src/index.ts'
        ),
        '@aicabinet/shared-rbac': path.resolve(
          __dirname,
          '../../packages/shared-rbac/src/index.ts'
        ),
        '@aicabinet/shared-types': path.resolve(
          __dirname,
          '../../packages/shared-types/src/index.ts'
        ),
        '@aicabinet/shared-api': path.resolve(__dirname, '../../packages/shared-api/src/index.ts'),
        '@aicabinet/shared-uni': path.resolve(__dirname, '../../packages/shared-uni/src'),
        '@aicabinet/shared-uni/format': path.resolve(
          __dirname,
          '../../packages/shared-uni/src/format.ts'
        )
      }
    },
    server: {
      host: '127.0.0.1',
      port: 3000,
      proxy: {
        '/api': {
          target: env.VITE_DEV_PROXY || 'http://localhost:8080',
          changeOrigin: true,
          headers: { Origin: env.VITE_DEV_ORIGIN || 'http://localhost' }
        },
        // 「DevOps 中心 / 日志中心」的同源内嵌路径（后端下发 /devops/grafana/…）。
        // 生产由网关 nginx 反代并加一层 Basic；dev 服务器原本没有这条前缀 ⇒ iframe 恒 404，
        // 而同一页的在线探针是后端发起的（能连上），于是出现「卡片显示在线、嵌入区空白」。
        // 这里直连 Grafana 发布端口（compose: 127.0.0.1:13000:3000，root_url 已含 /devops/grafana/
        // 子路径，故前缀不用 rewrite）；网关那层 Basic 在 dev 不需要，只需登录 Grafana 一次。
        '/devops': {
          target: env.VITE_DEV_DEVOPS_TARGET || 'http://127.0.0.1:13000',
          changeOrigin: true
        }
      }
    },
    // 生产包剔除 console.log/debug/info；warn/error 仅允许 DEV 或显式安全告警（见 admin-dev-log）
    esbuild: {
      pure: mode === 'production' ? ['console.log', 'console.debug', 'console.info'] : []
    },
    build: {
      outDir: OUT_DIR,
      emptyOutDir: true,
      chunkSizeWarningLimit: 1000,
      // 浏览器基线（本仓无 browserslist ⇒ 走 Vite 默认 build.target='modules'：
      // 原生 ESM + 动态 import + import.meta 的浏览器）。其中 modulepreload 原生支持始于
      // Chrome 66 / Edge 79 / Safari 11.3 / Firefox 115（2023-07），
      // 故基线内唯一缺它的是已过保的 Firefox 78–114。🔴 改 build.target 时须回来复核本段。
      //
      // 关掉 polyfill 的机制（读 vite 6.4.3 源码确认，**不是**「老浏览器丢预取」）：
      // build-import-analysis 里 `scriptRel = polyfill ? "'modulepreload'" : detectScriptRel()`
      // （dist/node/chunks/dep-Dm0c1Wj2.js:45517、:45419），而 detectScriptRel() 在
      // 不支持时返回 "preload"（:45465 再补 link.as="script"）。
      // ⇒ 支持的浏览器仍拿到 rel="modulepreload"（与改动前逐字相同）；
      //   缺支持的改走**浏览器原生 rel="preload"** —— 预取能力不变，只是换了机制。
      // 省掉的是原先注入入口的那段 IIFE（MutationObserver{subtree:true} + fetch 兜底），
      // 它在支持的浏览器里第一行就 early-return（relList.supports('modulepreload')）
      // ⇒ 对现代浏览器纯属解析开销（实测常驻入口 710B）。
      modulePreload: { polyfill: false },
      rollupOptions: {
        output: {
          manualChunks(id) {
            const norm = id.replace(/\\/g, '/');
            // 🔴 shared-dict 整块进 index 会让入口逼近预算线（实测 29.8KB in index）。
            // 门禁注释指定的正解是拆独立 chunk（control plane 字典数据），而不是继续抬入口额度。
            if (norm.includes('/packages/shared-dict/')) return 'shared-dict-vendor';
            if (!id.includes('node_modules')) return;
            // 避免把 CSS 硬塞进 JS chunk
            if (id.endsWith('.css')) return;
            if (norm.includes('/leaflet') || norm.includes('/leaflet.markercluster')) {
              return 'leaflet';
            }
            // echarts + zrender：重型图表库（已按需注册，见 src/utils/echarts.ts，压缩后仍 ~513KB）。
            // 必须独立成 vendor chunk —— 它是「第三方库」，不是「业务页面」。混在 route 类里
            // 会让 150KB 的业务页面预算对它失焦：既误报它，又让它 513KB 的体积把真正需要
            // 盯的业务膨胀掩盖在「largest route」之下。独立后由 ADMIN_BUDGET_ECHARTS_KB 单管。
            if (norm.includes('/echarts/') || norm.includes('/zrender/')) {
              return 'echarts-vendor';
            }
            // vue 与 element-plus 必须同 chunk：拆开会形成双向 import，生产 TDZ 白屏
            // （Circular chunk: element-plus → vue-vendor → element-plus）
            if (
              norm.includes('/element-plus/') ||
              norm.includes('/@element-plus/') ||
              norm.includes('/vue/') ||
              norm.includes('/vue-router/') ||
              norm.includes('/pinia/') ||
              norm.includes('/@vue/') ||
              norm.includes('/@vueuse/') ||
              norm.includes('/nprogress/')
            ) {
              return 'ui-vendor';
            }
          }
        }
      }
    }
  };
});
