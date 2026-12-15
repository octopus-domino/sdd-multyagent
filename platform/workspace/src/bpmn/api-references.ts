export type MissingRef={ref:string;uses:string[]};
function resolves(doc:unknown,ref:string){
 let path:string;
 try{path=decodeURIComponent(ref.slice(1));}catch{return false;}
 let node=doc;
 for(const part of path.slice(1).split("/")){
  if(/~(?![01])/.test(part))return false;
  const key=part.replace(/~1/g,"/").replace(/~0/g,"~");
  if(!node||typeof node!=="object"||!Object.hasOwn(node,key))return false;
  if(Array.isArray(node)&&!/^(0|[1-9]\d*)$/.test(key))return false;
  node=(node as Record<string,unknown>)[key];
 }
 return true;
}
// Resolve local pointers only. No fetching, following cycles or rewriting the signed source.
export function missingRefs(source?:string):MissingRef[]{
 if(!source)return [];
 let doc:unknown;
 try{doc=JSON.parse(source);}catch{return [];}
 const missing=new Map<string,string[]>(),known=new Map<string,boolean>();
 const stack:[unknown,string[]][]=[[doc,[]]];
 while(stack.length){
  const [value,path]=stack.pop()!;
  if(!value||typeof value!=="object"||path.length>128)continue;
  for(const [key,child] of Object.entries(value)){
   if(key==="$ref"&&typeof child==="string"&&child.startsWith("#/")){
    if(!known.has(child))known.set(child,resolves(doc,child));
    if(known.get(child))continue;
    const uses=missing.get(child)??[];
    const [root,route,verb,...rest]=path;
    uses.push(root==="paths"&&verb?verb.toUpperCase()+" "+route+" · "+rest.join(" → "):path.join(" → ")||"Документ");
    missing.set(child,uses);
   }else if(child&&typeof child==="object")stack.push([child,[...path,key]]);
  }
 }
 return [...missing].map(([ref,uses])=>({ref,uses}));
}
export function referenceRemark(rows:MissingRef[]){
 let text="Исправь только локальные $ref в openapi.json. Сверь имена и регистр с components. Если определения нет, добавь его по принятой модели. Сохрани operationId, статусы, поля, ограничения и примеры. Проверь все ссылки.";
 for(const {ref,uses} of rows){
  const line="\n"+ref+" — "+uses[0]+(uses.length>1?" (мест использования "+uses.length+")":"");
  if((text+line).length>1950)return text+"\nПроверь также остальные $ref.";
  text+=line;
 }
 return text;
}
