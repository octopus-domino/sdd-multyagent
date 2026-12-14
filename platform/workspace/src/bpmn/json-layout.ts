/** Only whitespace is changed. Preserve duplicate keys, numeric literals and escapes. */
export function jsonLayout(source:string,pretty=true):string{
 try{JSON.parse(source);}catch{return source;}
 const tokens=source.match(/"(?:\\.|[^"\\])*"|[{}[\],:]|[^\s{}[\],:"]+/g)??[];
 if(!pretty)return tokens.join("");
 let depth=0,out="";
 const newline=()=>"\n"+"  ".repeat(Math.min(depth,40));
 for(const [index,token] of tokens.entries()){
  if(token==="{"||token==="["){
   out+=token;
   depth++;
   if(!["}","]"].includes(tokens[index+1]))out+=newline();
  }else if(token==="}"||token==="]"){
   depth--;
   if(!["{","["].includes(tokens[index-1]))out+=newline();
   out+=token;
  }else out+=token===","?","+newline():token===":"?": ":token;
 }
 return out;
}
