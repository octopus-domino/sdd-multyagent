import {useEffect,useRef} from "react";
import {EditorState} from "@codemirror/state";
import {EditorView,keymap,lineNumbers} from "@codemirror/view";
import {json} from "@codemirror/lang-json";
import {defaultKeymap,history,historyKeymap} from "@codemirror/commands";
import {searchKeymap} from "@codemirror/search";
import {bracketMatching,foldGutter,foldKeymap,HighlightStyle,syntaxHighlighting} from "@codemirror/language";
import {tags} from "@lezer/highlight";
import {jsonLayout} from "./json-layout";

const colors=HighlightStyle.define([
 {tag:tags.propertyName,color:"#124b98",fontWeight:"600"},
 {tag:tags.string,color:"#096550"},
 {tag:tags.number,color:"#984405"},
 {tag:[tags.bool,tags.null],color:"#77349a"},
 {tag:tags.punctuation,color:"#4b586c"}
]);

export default function JsonCode({value,name,onChange,disabled=false}:{
 value:string;name:string;onChange?:(value:string)=>void;disabled?:boolean
}){
 const host=useRef<HTMLDivElement>(null),view=useRef<EditorView|null>(null);
 const emit=useRef(onChange),last=useRef(value);
 emit.current=onChange;
 const editable=!!onChange&&!disabled;
 useEffect(()=>{
  const editor=new EditorView({parent:host.current!,doc:jsonLayout(last.current),extensions:[
   json(),lineNumbers(),foldGutter(),bracketMatching(),syntaxHighlighting(colors),EditorView.lineWrapping,
   EditorView.contentAttributes.of({"aria-label":name,tabindex:"0",spellcheck:"false"}),
   EditorState.readOnly.of(!editable),EditorView.editable.of(editable),
   history(),keymap.of([...searchKeymap,...foldKeymap,...historyKeymap,...defaultKeymap]),
   EditorView.updateListener.of(update=>{
    if(!editable||!update.docChanged)return;
    const text=jsonLayout(update.state.doc.toString(),false);
    if(text===jsonLayout(last.current,false))return;
    last.current=text;
    emit.current?.(text);
   })
  ]});
  view.current=editor;
  return ()=>{view.current=null;editor.destroy();};
 },[name,editable]);
 useEffect(()=>{
  const editor=view.current;
  if(editor&&value!==last.current){
   last.current=value;
   editor.dispatch({changes:{from:0,to:editor.state.doc.length,insert:jsonLayout(value)}});
  }
 },[value]);
 return <div className="json-code" ref={host}/>;
}
