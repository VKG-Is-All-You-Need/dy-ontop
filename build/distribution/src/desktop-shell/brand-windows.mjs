import { readFile, writeFile } from 'node:fs/promises';
import { NtExecutable, NtExecutableResource } from 'resedit';

const [upstream, launcher, destination] = process.argv.slice(2);
const [upstreamBytes, launcherBytes] = await Promise.all([readFile(upstream), readFile(launcher)]);
const runtime = NtExecutable.from(upstreamBytes, { ignoreCert: true });
const branded = NtExecutableResource.from(NtExecutable.from(launcherBytes));
const resources = NtExecutableResource.from(runtime);
const identityTypes = new Set([3, 14, 16]); // RT_ICON, RT_GROUP_ICON, RT_VERSION
const identity = branded.entries.filter(entry => identityTypes.has(entry.type));
if ([...identityTypes].some(type => !identity.some(entry => entry.type === type))) {
  throw new Error('The Dynamic Ontop launcher is missing its Windows icon or version information.');
}
resources.entries = [...resources.entries.filter(entry => !identityTypes.has(entry.type)), ...identity];
resources.outputResource(runtime);
await writeFile(destination, Buffer.from(runtime.generate()), { flag: 'wx' });
