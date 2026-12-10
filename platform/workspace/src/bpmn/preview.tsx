import {createRoot} from "react-dom/client";
import ProcessDesigner from "./ProcessDesigner";
import "../styles.css";
const root=document.getElementById("root");
if(!root)throw Error("No root");
createRoot(root).render(<main className="bpmn-preview"><ProcessDesigner preview={true}/></main>);
