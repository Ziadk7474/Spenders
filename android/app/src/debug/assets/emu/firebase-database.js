export * from "https://www.gstatic.com/firebasejs/10.12.0/firebase-database.js?real=1";
import * as R from "https://www.gstatic.com/firebasejs/10.12.0/firebase-database.js?real=1";
const done = new WeakSet();
export function getDatabase(app){ const d = R.getDatabase(app); if(!done.has(d)){ done.add(d); R.connectDatabaseEmulator(d, '127.0.0.1', 9000); } return d; }
