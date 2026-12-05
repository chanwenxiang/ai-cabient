import { ElMessageBox } from 'element-plus';

/**
 * 前端版本更新检测（2026-10-14 审计补齐）。
 *
 * 后台是 SPA 且运营常驻一整天：发新版后，开着的标签页仍在跑旧 bundle，
 * 新旧接口字段错位时会「静默出错」。做法：
 * - 窗口聚焦/定时重新拉取当前 URL 的 HTML（cache: no-store）；
 * - 解析其中 vite 入口 `<script type="module" src="...">` 的指纹（生产为 hash 文件名）；
 * - 与加载时记录的入口比对，不同 ⇒ 弹「系统已更新」确认框 → 整页 reload。
 *
 * dev 环境入口固定为 /src/main.ts，指纹不变 ⇒ 不会误报。
 * 拉取失败（断网/网关异常）静默，交给断网横幅提示。
 */
let knownMainScript = '';
let checking = false;
let prompting = false;
/** 当前已安装的 teardown（null = 未启动）。 */
let stopActive: (() => void) | null = null;

function detectMainScript(html: string): string | null {
  const m = html.match(/<script[^>]+type="module"[^>]+src="([^"]+)"/);
  return m ? m[1] : null;
}

function currentMainScript(): string | null {
  const scripts = document.querySelectorAll<HTMLScriptElement>('script[type="module"][src]');
  const last = scripts[scripts.length - 1];
  return last ? last.getAttribute('src') : null;
}

/**
 * 启动版本检测，返回 {@code stop()}。
 *
 * <p>报告 §04#22（P2）：原实现只 addEventListener + setInterval，从不摘除——AdminLayout 每次
 * 重新挂载（重新登录、切换布局）都会再叠一份 focus 监听与一个 interval。叠 N 份 = 每 5 分钟
 * 发 N 次 HTML 请求与 N 次确认弹窗；模块变量 checking/prompting 只能阻止「同时进行」，
 * 挡不住同轮重复拉取。这里做两层：
 * <ol>
 *   <li>返回 stop()，调用方应在 onUnmounted 调用（AdminLayout.vue 的 onUnmounted 里）；
 *   <li>模块内幂等：再次 start 前先执行上一份 teardown。即使调用方忘记 stop，
 *       布局重挂载也不会叠加监听/定时器。</li>
 * </ol>
 */
export function startBuildVersionCheck(intervalMs = 5 * 60_000): () => void {
  // 幂等：先卸掉上一份，避免「每轮登录叠加一份」
  stopActive?.();

  knownMainScript = currentMainScript() || '';
  if (!knownMainScript) {
    stopActive = null;
    return () => {};
  }
  const check = async () => {
    if (checking || prompting) return;
    checking = true;
    try {
      const res = await fetch(window.location.href, { cache: 'no-store' });
      if (!res.ok) return;
      const fresh = detectMainScript(await res.text());
      if (!fresh || fresh === knownMainScript) return;
      prompting = true;
      try {
        await ElMessageBox.confirm(
          '检测到系统已发布新版本，请刷新页面以获取最新功能与修复。',
          '系统已更新',
          { confirmButtonText: '立即刷新', cancelButtonText: '稍后', type: 'info' }
        );
        window.location.reload();
      } catch {
        /* 用户选「稍后」：下个聚焦/定时周期再问 */
        prompting = false;
      }
    } catch {
      /* 断网等异常静默 */
    } finally {
      checking = false;
    }
  };
  window.addEventListener('focus', check);
  const timer = window.setInterval(check, intervalMs);
  const stop = () => {
    window.removeEventListener('focus', check);
    window.clearInterval(timer);
    if (stopActive === stop) {
      stopActive = null;
    }
  };
  stopActive = stop;
  return stop;
}
