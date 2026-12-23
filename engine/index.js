// Liliput's engine: what the native mini apps ask the Freenet node for, run in a hidden WebView whose base URL is the
// node. Kotlin calls LiliputEngine.call(id, method, argsJson); the answer comes back through LiliputBridge.done.
import { getFeed } from "./radica.js";
import { resolveHandle } from "./handles.js";
import { publish, globalFeed } from "./posts.js";
import { list as ortoList, put as ortoPut, fromPersona as ortoFromPersona, serverLogin as ortoServerLogin, blogInfo as ortoBlogInfo, listPosts as ortoListPosts, putPost as ortoPutPost, readBlog as ortoReadBlog, upload as ortoUpload, uploadProgress as ortoUploadProgress, uploadStop as ortoUploadStop } from "./orto.js";
import { newSecret, publicOf, fromVisoSeed, visoStart, visoFinish } from "./identity.js";
import { conversations, messages, send, edit, remove, clear, forget } from "./messages.js";
import { saveBackup, loadBackup } from "./backup.js";
import { runnerLeaderboard, runnerSubmitScore } from "./runner.js";
import { callWatch, callUnwatch, callStart, callAnswer, callHangup, callSetMuted, callSetCameraOff, callSwitchCamera, callState } from "./calls.js";

const methods = {
  feed: getFeed, resolveHandle, publish, globalFeed, ortoList, ortoPut, ortoFromPersona, ortoServerLogin, ortoBlogInfo, ortoListPosts, ortoPutPost, ortoReadBlog, ortoUpload, ortoUploadProgress, ortoUploadStop, newSecret, publicOf, fromVisoSeed, visoStart, visoFinish,
  conversations, messages, send, edit, remove, clear, forget, saveBackup, loadBackup,
  runnerLeaderboard, runnerSubmitScore,
  callWatch, callUnwatch, callStart, callAnswer, callHangup, callSetMuted, callSetCameraOff, callSwitchCamera, callState,
};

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
