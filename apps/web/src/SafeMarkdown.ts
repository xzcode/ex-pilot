import { defineComponent, h, type VNodeChild } from 'vue'
import CodeBlock from './CodeBlock.vue'

/** Deliberately text-only Markdown: no raw HTML, embedded media or executable URLs. */
function safeLink(value:string):string|undefined {
  try {
    const url = new URL(value)
    return ['https:','http:','mailto:'].includes(url.protocol) && !url.username && !url.password ? url.href : undefined
  } catch { return undefined }
}
function inline(source:string,depth=0):VNodeChild[] {
  if (depth > 5) return [source]
  const nodes:VNodeChild[] = [], absent = new Set<string>()
  let index=0,plain=0
  while(index<source.length) {
    let end=-1,length=0,node:VNodeChild|undefined
    const image=source[index]==='!'&&source[index+1]==='['
    if((source[index]==='['||image)&&!absent.has('link')) {
      const labelStart=index+(image?2:1),labelEnd=source.indexOf('](',labelStart)
      if(labelEnd<0)absent.add('link')
      else {
        const close=source.indexOf(')',labelEnd+2)
        if(close<0)absent.add('link')
        else {
          end=close+1;length=end-index
          const href=image?undefined:safeLink(source.slice(labelEnd+2,close))
          node=href?h('a',{href,target:'_blank',rel:'noopener noreferrer',referrerpolicy:'no-referrer'},inline(source.slice(labelStart,labelEnd),depth+1)):source.slice(index,end)
        }
      }
    } else {
      const pair=source.slice(index,index+2)
      const marker=source.charCodeAt(index)===96?String.fromCharCode(96):['**','__','~~'].includes(pair)?pair:['*','_'].includes(source[index]??'')?source[index]! : ''
      if(marker&&!absent.has(marker)) {
        const close=source.indexOf(marker,index+marker.length)
        if(close<0)absent.add(marker)
        else if(close>index+marker.length) {
          end=close+marker.length;length=end-index
          const content=source.slice(index+marker.length,close)
          node=marker.charCodeAt(0)===96?h('code',content):h(marker==='~~'?'del':marker.length===2?'strong':'em',inline(content,depth+1))
        }
      }
    }
    if(length>0&&node!==undefined) {
      if(index>plain)nodes.push(source.slice(plain,index))
      nodes.push(node);index=end;plain=end
    }else index++
  }
  if(plain<source.length)nodes.push(source.slice(plain))
  return nodes
}
function cells(line:string) {
  const trimmed=line.trim().replace(/^\|/,'').replace(/\|$/,'')
  return trimmed.split('|').map(cell=>cell.trim())
}
function blocks(source:string):VNodeChild[] {
  const lines=source.replace(/\r\n?/g,'\n').split('\n'), result:VNodeChild[]=[]
  let index=0
  const start=(line:string)=>/^(?: {0,3}#{1,6} | {0,3}>| {0,3}(?:[-+*]|\d+\.) |\s*[\x60~]{3,}| {0,3}(?:-{3,}|\*{3,}|_{3,})\s*$)/.test(line)
  while(index<lines.length) {
    const line=lines[index] ?? ''
    if(!line.trim()){index++;continue}
    const fence=line.match(/^ {0,3}([\x60]{3,}|~{3,})\s*([A-Za-z0-9_+-]*)[^\n]*$/)
    if(fence) {
      const mark=fence[1] ?? '', language=fence[2] ?? '', code:string[]=[]
      index++
      while(index<lines.length) {
        const next=lines[index] ?? ''
        if(next.trim().length>=mark.length && [...next.trim()].every(char=>char===mark[0])) {index++;break}
        code.push(next);index++
      }
      result.push(h(CodeBlock,{code:code.join('\n'),language}));continue
    }
    const heading=line.match(/^ {0,3}(#{1,6}) (.+)$/)
    if(heading) {result.push(h('h'+(heading[1]?.length ?? 2),inline((heading[2] ?? '').replace(/\s+#+\s*$/,''))));index++;continue}
    if(/^ {0,3}(?:-{3,}|\*{3,}|_{3,})\s*$/.test(line)){result.push(h('hr'));index++;continue}
    if(/^ {0,3}>/.test(line)) {
      const quote:string[]=[]
      while(index<lines.length && /^ {0,3}>/.test(lines[index] ?? '')){quote.push((lines[index] ?? '').replace(/^ {0,3}> ?/,''));index++}
      result.push(h('blockquote',quote.flatMap((part,i)=>i?[h('br'),...inline(part)]:inline(part))));continue
    }
    const item=line.match(/^ {0,3}([-+*]|\d+\.) (.*)$/)
    if(item) {
      const ordered=/^\d/.test(item[1] ?? ''), items:VNodeChild[]=[]
      while(index<lines.length) {
        const next=(lines[index] ?? '').match(/^ {0,3}([-+*]|\d+\.) (.*)$/)
        if(!next || /^\d/.test(next[1] ?? '')!==ordered)break
        items.push(h('li',inline(next[2] ?? '')));index++
      }
      result.push(h(ordered?'ol':'ul',ordered?{start:Number.parseInt(item[1] ?? '1')}:{},items));continue
    }
    const separator=lines[index+1] ?? ''
    if(line.includes('|') && /^\s*\|?\s*:?-{3,}:?\s*(?:\|\s*:?-{3,}:?\s*)+\|?\s*$/.test(separator)) {
      const headers=cells(line), rows:VNodeChild[]=[]
      index+=2
      while(index<lines.length && (lines[index] ?? '').includes('|') && (lines[index] ?? '').trim()) {
        const values=cells(lines[index] ?? '')
        rows.push(h('tr',headers.map((_,i)=>h('td',inline(values[i] ?? '')))));index++
      }
      result.push(h('div',{class:'chat-table'},[h('table',[h('thead',[h('tr',headers.map(value=>h('th',inline(value))))]),h('tbody',rows)])]));continue
    }
    const paragraph:string[]=[line];index++
    while(index<lines.length && (lines[index] ?? '').trim() && !start(lines[index] ?? '')) {
      if((lines[index] ?? '').includes('|') && /^\s*\|?\s*:?-{3,}/.test(lines[index+1] ?? '')) break
      paragraph.push(lines[index] ?? '');index++
    }
    result.push(h('p',paragraph.flatMap((part,i)=>i?[h('br'),...inline(part)]:inline(part))))
  }
  return result
}
export default defineComponent({
  name:'SafeMarkdown',
  props:{source:{type:String,required:true}},
  setup:props=>()=>h('div',{class:'chat-markdown'},blocks(props.source))
})
