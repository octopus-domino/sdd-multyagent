import {KeycloakLogin} from "../KeycloakLogin";
import {useState,type FormEvent} from "react";
import {createRoot} from "react-dom/client";
import TeamProcessShell from "./TeamProcessShell";
import {me,type Identity} from "./runtime-api";
import {errorText} from "../api";
import "../styles.css";
import "./designer.css";
function App(){
 const [token,setToken]=useState(""),[credential,setCredential]=useState(""),[identity,setIdentity]=useState<Identity|null>(null),[busy,setBusy]=useState(false),[error,setError]=useState("");
 async function login(e:FormEvent){e.preventDefault();setBusy(true);setError("");try{const who=await me(credential.trim());setToken(credential.trim());setIdentity(who);setCredential("");}catch(ex){setError(errorText(ex));}finally{setBusy(false);}}
 if(!identity)return <main className="bpmn-login"><section className="panel"><span className="eyebrow">SDD · Интеграционный контур</span><h1>Процессы команды</h1><p>Войдите под своей локальной учётной записью. Токен остаётся только в памяти браузера.</p><form onSubmit={login}><label>Токен доступа<input type="password" autoComplete="off" value={credential} onChange={e=>setCredential(e.target.value)}/></label><button className="primary" disabled={busy||credential.length<32}>Войти</button></form>{error&&<p className="notice error" role="alert">{error}</p>}</section></main>;
 return <TeamProcessShell token={token} identity={identity} onLogout={()=>{setToken("");setIdentity(null);}}/>;
}
const root=document.getElementById("root");if(!root)throw Error("No root");createRoot(root).render(
 <KeycloakLogin pilot={<App/>} identify={me}>
   {(token,identity,onLogout)=><TeamProcessShell token={token} identity={identity} onLogout={onLogout}/>}
 </KeycloakLogin>);
