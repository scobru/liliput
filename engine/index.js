// Liliput's engine: what the native mini apps ask the Freenet node for, run in a hidden WebView whose base URL is the
// node. Kotlin calls LiliputEngine.call(id, method, argsJson); the answer comes back through LiliputBridge.done.
import { getFeed } from "./radica.js";
import { conversations, messages, newSecret, publicOf, send } from "./messages.js";

const methods = { feed: getFeed, newSecret, publicOf, conversations, messages, send };

window.LiliputEngine = {
  call(id, method, argsJson) {
    Promise.resolve()
      .then(() => {
        const fn = methods[method];
        if (!fn) throw new Error(`unknown method ${method}`);
        return fn(...JSON.parse(argsJson));
      })
      .then(
        (r) => window.LiliputBridge.done(id, JSON.stringify(r ?? null), ""),
        (e) => window.LiliputBridge.done(id, "", String(e?.message ?? e)),
      );
  },
};
