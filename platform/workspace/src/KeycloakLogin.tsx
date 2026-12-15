import {useEffect,useState,type ReactNode} from "react";
import Keycloak from "keycloak-js";
import {setBearerResolver,errorText} from "./api";

type Result={mode:"pilot"}|{mode:"keycloak";client:Keycloak;redirectUri:string};
let initialization:Promise<Result>|undefined;

async function start():Promise<Result>{
 const response=await fetch("/v1/auth/config",{redirect:"error",cache:"no-store",credentials:"omit"});
 if(!response.ok)throw Error();
 const cfg=await response.json();
 if(cfg.mode==="pilot")return {mode:"pilot"};
 const issuer=new URL(cfg.issuer);
 const match=/^\/realms\/([a-zA-Z0-9._-]+)$/.exec(issuer.pathname);
 const local=location.origin==="http://127.0.0.1:5180"&&cfg.issuer==="http://127.0.0.1:5190/realms/sdd";
 if(cfg.mode!=="keycloak"||!match||(!local&&(issuer.protocol!=="https:"||issuer.origin!==location.origin))||
    cfg.clientId!=="sdd-workspace")throw Error();
 const client=new Keycloak({url:issuer.origin,realm:match[1],clientId:cfg.clientId});
 const redirectUri=location.origin+location.pathname;
 await client.init({pkceMethod:"S256",flow:"standard",responseMode:"fragment",
   checkLoginIframe:false,redirectUri,enableLogging:false});
 return {mode:"keycloak",client,redirectUri};
}

export function KeycloakLogin<T>({pilot,identify,children}:{
 pilot:ReactNode;identify:(token:string)=>Promise<T>;
 children:(token:string,identity:T,logout:()=>void)=>ReactNode
}){
 const [state,setState]=useState<Result>();
 const [session,setSession]=useState<{handle:string;identity:T}>();
 const [error,setError]=useState("");
 useEffect(()=>{
   let active=true;
   (initialization??=start()).then(async result=>{
     if(!active)return;
     setState(result);
     if(result.mode==="pilot"||!result.client.authenticated)return;
     const client=result.client;
     const handle="sso-"+crypto.randomUUID();
     setBearerResolver(async current=>{
       if(current!==handle||!active)throw Error();
       try{
         await client.updateToken(30);
         if(!active||!client.token)throw Error();
         return client.token;
       }catch{
         if(active){setSession(undefined);setError("Сеанс завершён. Войдите снова.");client.clearToken();}
         throw Error();
       }
     });
     try{
       const identity=await identify(handle);
       if(active)setSession({identity,handle});
     }catch(e){if(active)setError(errorText(e));}
   }).catch(()=>{if(active)setError("Не удалось проверить настройки входа. Обновите страницу или обратитесь к администратору.");});
   return ()=>{active=false;setBearerResolver();};
 },[identify]);
 if(state?.mode==="pilot")return <>{pilot}</>;
 function logout(){
   if(state?.mode!=="keycloak")return;
   setSession(undefined);setBearerResolver(async()=>{throw Error();});
   void state.client.logout({redirectUri:state.redirectUri}).catch(()=>{
     state.client.clearToken();setError("Локальная сессия закрыта. Проверьте выход из Keycloak.");
   });
 }
 if(session&&!error)return <>{children(session.handle,session.identity,logout)}</>;
 return <main className="bpmn-login"><section className="panel"><h1>Рабочее пространство</h1>
   {error&&<p role="alert">{error}</p>}
   {!state&&!error&&<p>Проверяем способ входа…</p>}
   {state?.mode==="keycloak"&&(state.client.authenticated?
    error?<button onClick={logout}>Сменить учётную запись</button>:<p>Проверяем доступ к команде…</p>:
    <button className="primary" onClick={()=>void state.client.login({redirectUri:state.redirectUri})
      .catch(()=>setError("Не удалось начать вход."))}>Войти через Keycloak</button>)}
 </section></main>;
}
