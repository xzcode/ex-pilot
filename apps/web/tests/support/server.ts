import { readFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { join } from 'node:path'

const root = fileURLToPath(new URL('../../../../',import.meta.url))
const version = readFileSync(join(root,'pom.xml'),'utf8').match(/<version>([^<]+)<\/version>/)?.[1]
if (!version || !/^\d+\.\d+\.\d+(?:-[A-Za-z0-9.-]+)?$/.test(version)) throw new Error('Cannot determine the application version from the root POM')
export const serverJar = join(root,'execvori-server','target','execvori-server-' + version + '.jar')
