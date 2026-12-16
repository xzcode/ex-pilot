import {sessionAttachmentBytes,type SessionAttachment} from './api'

export interface RunImageReference { id:string; sha256:string }
export const MAX_RUN_IMAGES=4
export const MAX_RUN_IMAGE_BYTES=1024*1024
const UUID=/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i
const SHA=/^[a-f0-9]{64}$/
export function validImageReferences(value:unknown):value is RunImageReference[]{
  return Array.isArray(value)&&value.length>0&&value.length<=MAX_RUN_IMAGES
    &&value.every(item=>item&&typeof item==='object'&&!Array.isArray(item)&&Object.keys(item).length===2
      &&typeof item.id==='string'&&UUID.test(item.id)&&typeof item.sha256==='string'&&SHA.test(item.sha256))
    &&new Set(value.map(item=>item.id.toLowerCase())).size===value.length
}
export function validImageMetadata(item:unknown,sessionId:string):item is SessionAttachment{
  if(!item||typeof item!=='object')return false
  const value=item as SessionAttachment
  return value.sessionId===sessionId&&typeof value.id==='string'&&UUID.test(value.id)
    &&typeof value.name==='string'&&value.name.length>0&&value.name.length<=255
    &&typeof value.sha256==='string'&&SHA.test(value.sha256)
    &&['image/png','image/jpeg'].includes(value.declaredMediaType)
    &&Number.isSafeInteger(value.sizeBytes)&&value.sizeBytes>0&&value.sizeBytes<=MAX_RUN_IMAGE_BYTES
}
export function validImageSelection(items:unknown,sessionId:string):items is SessionAttachment[]{
  return Array.isArray(items)&&items.length<=MAX_RUN_IMAGES&&items.every(item=>validImageMetadata(item,sessionId))
    &&new Set(items.map(item=>item.id.toLowerCase())).size===items.length
    &&items.reduce((sum,item)=>sum+item.sizeBytes,0)<=MAX_RUN_IMAGE_BYTES
}
export function imageReferences(items:SessionAttachment[]):RunImageReference[]{
  return items.map(({id,sha256})=>({id,sha256}))
}
export function formatImageBytes(bytes:number){return bytes>=1048576?(bytes/1048576).toFixed(1)+' MiB':bytes>=1024?(bytes/1024).toFixed(1)+' KiB':bytes+' B'}

// Check dimensions before handing untrusted raster bytes to the browser decoder.
export function imageDimensions(bytes:ArrayBuffer,mime:string):[number,number]|undefined{
  const b=new Uint8Array(bytes),v=new DataView(bytes)
  if(mime==='image/png'&&b.length>=24&&[137,80,78,71,13,10,26,10].every((n,i)=>b[i]===n)
    &&v.getUint32(8)===13&&v.getUint32(12)===0x49484452)return [v.getUint32(16),v.getUint32(20)]
  if(mime!=='image/jpeg'||b.length<4||b[0]!==255||b[1]!==216)return
  const sof=new Set([0xc0,0xc1,0xc2,0xc3,0xc5,0xc6,0xc7,0xc9,0xca,0xcb,0xcd,0xce,0xcf])
  let i=2
  while(i+4<=b.length){
    if(b[i++]!==255)return
    while(i<b.length&&b[i]===255)i++
    const marker=b[i++]
    if(marker===0xd9||marker===0xda||marker===undefined)return
    if(marker===0x01||(marker>=0xd0&&marker<=0xd7))continue
    if(i+2>b.length)return
    const length=v.getUint16(i)
    if(length<2||i+length>b.length)return
    if(sof.has(marker)&&length>=8)return [v.getUint16(i+5),v.getUint16(i+3)]
    i+=length
  }
}
export async function verifiedImageData(item:SessionAttachment,signal?:AbortSignal):Promise<string>{
  if(!validImageMetadata(item,item.sessionId))throw new Error('Unsupported image input')
  const bytes=await sessionAttachmentBytes(item,signal)
  const size=imageDimensions(bytes,item.declaredMediaType)
  if(!size||size[0]<1||size[1]<1||size[0]>4096||size[1]>4096||size[0]*size[1]>8_000_000)
    throw new Error('Image dimensions or format are unsupported')
  return new Promise((resolve,reject)=>{
    const reader=new FileReader()
    reader.onerror=()=>reject(new Error('Image read failed'))
    reader.onload=()=>typeof reader.result==='string'?resolve(reader.result):reject(new Error('Image read failed'))
    reader.readAsDataURL(new Blob([bytes],{type:item.declaredMediaType}))
  })
}
