type PromiseWithFinally = Promise<unknown> & {
  finally?: (onfinally?: (() => unknown) | null) => Promise<unknown>;
};

/**
 * `Promise.prototype.finally` 垫片实现（规范语义，2026-12-10 审查 §11 P3 修正）。
 *
 * 旧实现只**同步**调一次 `onfinally()` 就透传原值：回调返回 Promise 时不会等它 settle。
 * 规范要求 `thenFinally` 先 `PromiseResolve(onfinally())`，等它 settle 后再透传原值/原异常
 * —— 回调返回 rejected promise 时，`finally` 之后的链必须跟着 reject。
 *
 * 现状核对：仓内 14 处 `.finally(` 调用点的回调都不返回 Promise，故旧实现在现网无影响；
 * 这里补齐语义，避免下一个调用者踩坑。导出成纯函数是为了能在 node 单测里直接验
 * （node 有原生 `finally`，垫片不会被安装）。
 */
export function promiseFinallyPolyfill(
  promise: Promise<unknown>,
  onfinally?: (() => unknown) | null
): Promise<unknown> {
  if (typeof onfinally !== 'function') {
    // 非函数回调：等价于 then(透传, 抛出)，不引入额外 tick 语义差异
    return promise.then(
      (value) => value,
      (reason) => {
        throw reason;
      }
    );
  }
  return promise.then(
    (value) => Promise.resolve(onfinally()).then(() => value),
    (reason) =>
      Promise.resolve(onfinally()).then(() => {
        throw reason;
      })
  );
}

if (typeof Promise !== 'undefined' && Promise.prototype) {
  const promisePrototype = Promise.prototype as PromiseWithFinally;
  if (typeof promisePrototype.finally !== 'function') {
    Object.defineProperty(promisePrototype, 'finally', {
      configurable: true,
      writable: true,
      value: function (this: Promise<unknown>, onfinally?: (() => unknown) | null) {
        return promiseFinallyPolyfill(this, onfinally);
      }
    });
  }
}

if (typeof Object !== 'undefined' && typeof Object.entries !== 'function') {
  Object.defineProperty(Object, 'entries', {
    configurable: true,
    writable: true,
    value: function (value: Record<string, unknown>) {
      const entries: Array<[string, unknown]> = [];
      if (value != null) {
        for (const key of Object.keys(Object(value))) entries.push([key, value[key]]);
      }
      return entries;
    }
  });
}

/**
 * `String.prototype.replaceAll` 垫片实现（2026-12-10 审查 §11 P3 修正）。
 *
 * 规范要求：传入**非全局正则**必须抛 `TypeError`（否则只会替换第一处，静默错）。
 * 旧实现直接 `this.replace(search, replacement)` ⇒ 非全局正则静默只替第一处。
 * 现网调用点都传 `/g` 正则或字符串，故无现网影响；这里补齐语义。
 */
export function stringReplaceAllPolyfill(
  target: string,
  search: string | RegExp,
  replacement: string
): string {
  if (search instanceof RegExp) {
    if (!search.global) {
      throw new TypeError('replaceAll must be called with a global RegExp');
    }
    return target.replace(search, replacement);
  }
  const escaped = search.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
  return target.replace(new RegExp(escaped, 'g'), replacement);
}

if (typeof String !== 'undefined' && String.prototype) {
  const stringPrototype = String.prototype as string & {
    replaceAll?: (search: string | RegExp, replacement: string) => string;
  };
  if (typeof stringPrototype.replaceAll !== 'function') {
    Object.defineProperty(stringPrototype, 'replaceAll', {
      configurable: true,
      writable: true,
      value: function (this: string, search: string | RegExp, replacement: string) {
        return stringReplaceAllPolyfill(this, search, replacement);
      }
    });
  }
}
