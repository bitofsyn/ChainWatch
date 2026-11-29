import React from "react";
import ReactDOM from "react-dom/client";
import App from "./App";
import { AuthProvider } from "./contexts/AuthContext";
import { normalizeEntryPath } from "./lib/router";
import { wakeServers } from "./lib/wake";
import "./styles.css";

normalizeEntryPath();
// 첫 API 호출과 함께 잠든 서버를 깨우기 시작해 기다리는 시간을 줄인다.
void wakeServers();

ReactDOM.createRoot(document.getElementById("root")!).render(
  <React.StrictMode>
    <AuthProvider>
      <App />
    </AuthProvider>
  </React.StrictMode>
);
