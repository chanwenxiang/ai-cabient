type PromiseWithFinally = Promise<unknown> & {
  finally?: (onfinally?: (() => void) | null) => Promise<unknown>;
};

if (typeof Promise !== 'undefined' && Promise.prototype) {
  const promisePrototype = Promise.prototype as PromiseWithFinally;
  if (typeof promisePrototype.finally !== 'function') {
    Object.defineProperty(promisePrototype, 'finally', {
      configurable: true,
      writable: true,
      value: function (this: Promise<unknown>, onfinally?: (() => void) | null) {
        return this.then(
          (value) => {
            if (typeof onfinally === 'function') onfinally();
            return value;
          },
          (reason) => {
            if (typeof onfinally === 'function') onfinally();
            throw reason;
          }
        );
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

if (typeof String !== 'undefined' && String.prototype) {
  const stringPrototype = String.prototype as string & {
    replaceAll?: (search: string | RegExp, replacement: string) => string;
  };
  if (typeof stringPrototype.replaceAll !== 'function') {
    Object.defineProperty(stringPrototype, 'replaceAll', {
      configurable: true,
      writable: true,
      value: function (this: string, search: string | RegExp, replacement: string) {
        if (search instanceof RegExp) return this.replace(search, replacement);
        const escaped = search.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
        return this.replace(new RegExp(escaped, 'g'), replacement);
      }
    });
  }
}
