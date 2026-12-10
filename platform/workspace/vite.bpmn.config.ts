import {defineConfig} from "vite";
import {fileURLToPath} from "node:url";
const workspace=fileURLToPath(new URL(".",import.meta.url));
const templates=fileURLToPath(new URL("../../architecture/bpmn/",import.meta.url));
// Isolated synthetic preview. No API proxy to the running pilot.
export default defineConfig({
 base:"./",
 server:{host:"127.0.0.1",port:5174,strictPort:true,fs:{strict:true,allow:[workspace,templates]}},
 build:{outDir:"dist-bpmn-preview",emptyOutDir:true,sourcemap:false,target:"es2022",rollupOptions:{input:fileURLToPath(new URL("bpmn-preview.html",import.meta.url))}}
});
