// The desktop host exposes only two user-initiated chooser commands.
// In the browser/remote console there is intentionally no native path API.
type Chooser = 'pick_workspace_folder'|'pick_agent_executable'
function core(){
  return (window as Window&{__TAURI__?:{core?:{invoke:<T>(command:string)=>Promise<T>}}}).__TAURI__?.core
}
export function nativeChooserAvailable(){return typeof core()?.invoke==='function'}
export async function chooseNativePath(command:Chooser):Promise<string|null>{
  const host=core()
  if(!host)throw new Error('Native path selection is not available in this browser.')
  const value=await host.invoke<string|null>(command)
  if(value!==null&&(typeof value!=='string'||!value||value.length>4096))throw new Error('Invalid path returned by the native chooser.')
  return value
}
