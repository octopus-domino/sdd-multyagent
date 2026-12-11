import {defineConfig} from "vite";
import {fileURLToPath} from "node:url";
export default defineConfig({
 base:"./",
 build:{outDir:"dist-bpmn-pilot",emptyOutDir:true,sourcemap:false,target:"es2022",
 rollupOptions:{input:fileURLToPath(new URL("bpmn-pilot.html",import.meta.url))}}
});
