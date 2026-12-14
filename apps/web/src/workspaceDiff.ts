/** Exact line tokens retain terminators; a bounded LCS never blocks the UI on large files. */
export type DiffLine = {kind:'same'|'added'|'removed'; before:number|null; after:number|null; text:string}
export type LineComparison = {rows:DiffLine[];added:number;removed:number;limited:boolean}
export function splitFileLines(value:string):string[] {
  return value.match(/[^\n]*\n|[^\n]+$/g) ?? []
}
export function compareLines(before:string,after:string):LineComparison {
  const left=splitFileLines(before),right=splitFileLines(after)
  const n=left.length,m=right.length
  const result:LineComparison={rows:[],added:0,removed:0,limited:false}
  if(n+m>6000){result.limited=true;return result}
  let prefix=0,suffix=0
  while(prefix<n&&prefix<m&&left[prefix]===right[prefix])prefix++
  while(suffix<n-prefix&&suffix<m-prefix&&left[n-1-suffix]===right[m-1-suffix])suffix++
  const a=n-prefix-suffix,b=m-prefix-suffix,width=b+1
  if((a+1)*width>1_000_000){result.limited=true;return result}
  const lengths=new Uint32Array((a+1)*width)
  for(let i=a-1;i>=0;i--)for(let j=b-1;j>=0;j--){
    lengths[i*width+j]=left[prefix+i]===right[prefix+j]?1+lengths[(i+1)*width+j+1]:Math.max(lengths[(i+1)*width+j],lengths[i*width+j+1])
  }
  const same=(i:number,j:number)=>result.rows.push({kind:'same',before:i+1,after:j+1,text:left[i]})
  for(let i=0;i<prefix;i++)same(i,i)
  let i=0,j=0
  while(i<a||j<b){
    if(i<a&&j<b&&left[prefix+i]===right[prefix+j]){same(prefix+i,prefix+j);i++;j++}
    else if(i<a&&(j===b||lengths[(i+1)*width+j]>=lengths[i*width+j+1])){
      result.rows.push({kind:'removed',before:prefix+i+1,after:null,text:left[prefix+i]});result.removed++;i++
    }else{
      result.rows.push({kind:'added',before:null,after:prefix+j+1,text:right[prefix+j]});result.added++;j++
    }
  }
  for(let k=0;k<suffix;k++)same(n-suffix+k,m-suffix+k)
  return result
}
