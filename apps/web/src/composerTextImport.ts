/** Browser-only, reviewed text import. This does not introduce an attachment transport. */
export const MAX_PROMPT_UNITS = 16384
export const MAX_JSON_BYTES = 64 * 1024
export const textFileAccept = 'text/*,.txt,.md,.markdown,.csv,.tsv,.json,.jsonl,.xml,.yaml,.yml,.log,.html,.css,.js,.ts,.jsx,.tsx,.vue,.java,.py,.go,.rs,.sh,.sql,.c,.cpp,.h,.hpp,.properties,.toml,.ini,.conf'
const extensions = new Set(textFileAccept.split(',').filter(value=>value.startsWith('.')))
const forbiddenControls = /[\u0000-\u0008\u000b\u000c\u000e-\u001f\u007f-\u009f]/
export function supportedTextFile(name:string,mime:string):boolean {
  if (!name || forbiddenControls.test(name) || /[\r\n\t]/.test(name)) return false
  const dot=name.lastIndexOf('.')
  const extension=dot>=0?name.slice(dot).toLowerCase():''
  return extensions.has(extension) || (!extension && (mime.startsWith('text/') || /^(README|LICENSE|NOTICE|CHANGELOG|Makefile|Dockerfile)$/i.test(name)))
}
export function decodeImport(bytes:ArrayBuffer):string {
  const content=new TextDecoder('utf-8',{fatal:true}).decode(bytes)
  if (!content.trim() || forbiddenControls.test(content)) throw new Error('Unsupported text')
  return content
}
export function fileTextBlock(name:string,content:string):string {
  return '--- Imported text: '+JSON.stringify(name)+' ---\n'+content+'\n--- End imported text ---'
}
export function appendImportedText(prompt:string,block:string):string {
  return prompt+(prompt.length?'\n\n':'')+block
}
export function taskPromptBytes(prompt:string,images:readonly {id:string;sha256:string}[]=[]):number {
  // Conservative measurement of the ordinary run submission, including reviewed image refs.
  return new TextEncoder().encode(JSON.stringify({
    sessionId:'00000000-0000-0000-0000-000000000000',prompt,scenario:'approval',...(images.length?{attachments:images}:{})
  })).byteLength
}
export function fitsTaskPrompt(prompt:string,images:readonly {id:string;sha256:string}[]=[]):boolean {
  return prompt.length<=MAX_PROMPT_UNITS&&taskPromptBytes(prompt,images)<=MAX_JSON_BYTES
}

export function documentTextBlock(name:string,sha256:string,content:string,truncated:boolean):string {
  const label='--- Reviewed document excerpt: '+JSON.stringify(name)+' (source SHA-256: '+sha256+
    '; '+(truncated?'partial extraction':'text extraction')+') ---'
  return label+'\n'+content+'\n--- End reviewed document excerpt ---'
}
export function validExcerpt(content:string):boolean {
  return !!content.trim()&&!forbiddenControls.test(content)
}
