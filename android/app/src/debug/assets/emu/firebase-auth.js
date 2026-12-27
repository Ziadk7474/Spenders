export * from "https://www.gstatic.com/firebasejs/10.12.0/firebase-auth.js?real=1";
import * as R from "https://www.gstatic.com/firebasejs/10.12.0/firebase-auth.js?real=1";
const done = new WeakSet();
export function getAuth(app){ const a = R.getAuth(app); if(!done.has(a)){ done.add(a); R.connectAuthEmulator(a, 'http://127.0.0.1:9099', { disableWarnings:true }); } return a; }
