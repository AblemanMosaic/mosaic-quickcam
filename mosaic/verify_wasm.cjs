// Independent WebAssembly execution using the existing Mosaic Compiler JS target.
const fs = require('fs');
const path = require('path');

const [compilerRoot, hlirPath, wasmPath, casesPath] = process.argv.slice(2);
const W = require(path.join(compilerRoot, 'wasm', 'sh2-wasm-f64-strict.js'));
const compiled = W.compile(fs.readFileSync(hlirPath, 'latin1'));
const nativeCompilerWasm = fs.readFileSync(wasmPath);
if (!Buffer.from(compiled.bytes).equals(nativeCompilerWasm)) {
  throw new Error('Native Mosaic Compiler WASM bytes differ from strict JS target');
}
const cases = JSON.parse(fs.readFileSync(casesPath, 'utf8'));
for (const item of cases) {
  const observed = W.instantiate(compiled).run(Uint8Array.from(item.input));
  if (observed.halt !== item.halt ||
      JSON.stringify(Array.from(observed.output)) !== JSON.stringify(item.output)) {
    throw new Error(`WASM mismatch for ${JSON.stringify(item.input)}: ${JSON.stringify({halt: observed.halt, output: Array.from(observed.output)})}`);
  }
}
console.log(`WASM PASS ${cases.length} cases; native compiler bytes match strict target`);
