import {imageDimensions} from './imageInputs'

export const MAX_PREPARE_SOURCE_BYTES=10*1024*1024
export const PREPARED_IMAGE_BYTES=128*1024
export const MAX_PREPARED_SIDE=1600
const MAX_SOURCE_SIDE=8192
const MAX_SOURCE_PIXELS=24_000_000

export function canPrepareImage(mime:string,size:number){
  return ['image/png','image/jpeg'].includes(mime)&&Number.isSafeInteger(size)&&size>0&&size<=MAX_PREPARE_SOURCE_BYTES
}

/** Explicit browser-only derivative; no staging, provider call or mutation of original bytes. */
export async function prepareImageCopy(name:string,mime:string,bytes:ArrayBuffer):Promise<File>{
  if(!canPrepareImage(mime,bytes.byteLength))throw new Error('Unsupported source image')
  const dimensions=imageDimensions(bytes,mime)
  if(!dimensions||dimensions.some(side=>side<1||side>MAX_SOURCE_SIDE)||dimensions[0]*dimensions[1]>MAX_SOURCE_PIXELS)
    throw new Error('Source dimensions exceed the preview decode limit')
  const bitmap=await createImageBitmap(new Blob([bytes],{type:mime}))
  const canvas=document.createElement('canvas')
  try{
    if(!bitmap.width||!bitmap.height||bitmap.width>MAX_SOURCE_SIDE||bitmap.height>MAX_SOURCE_SIDE||bitmap.width*bitmap.height>MAX_SOURCE_PIXELS)
      throw new Error('Decoded source dimensions exceed the limit')
    const context=canvas.getContext('2d',{alpha:false})
    if(!context)throw new Error('Image conversion unavailable')
    // Preserve aspect ratio, never upscale. A finite ladder of scales/qualities
    // avoids uncontrolled compression work on incompressible inputs.
    const initial=Math.min(1,MAX_PREPARED_SIDE/Math.max(bitmap.width,bitmap.height))
    for(const factor of [1,0.8,0.64,0.5,0.4,0.32,0.25,0.18]){
      canvas.width=Math.max(1,Math.floor(bitmap.width*initial*factor))
      canvas.height=Math.max(1,Math.floor(bitmap.height*initial*factor))
      context.fillStyle='#ffffff'
      context.fillRect(0,0,canvas.width,canvas.height)
      context.imageSmoothingQuality='high'
      context.drawImage(bitmap,0,0,canvas.width,canvas.height)
      for(const quality of [0.9,0.76,0.62,0.48]){
        const blob=await new Promise<Blob|null>(resolve=>canvas.toBlob(resolve,'image/jpeg',quality))
        if(blob?.type==='image/jpeg'&&blob.size>0&&blob.size<=PREPARED_IMAGE_BYTES){
          const stem=Array.from(name.replace(/\.[^.]+$/,'').replace(/[\/\\\u0000-\u001f\u007f-\u009f]/g,'_')).slice(0,100).join('')||'image'
          return new File([blob],stem+'-prepared.jpg',{type:'image/jpeg'})
        }
      }
    }
    throw new Error('Cannot fit the derivative into the selected budget')
  }finally{bitmap.close();canvas.width=0;canvas.height=0}
}
