import { chromium } from '/home/claude/.npm-global/lib/node_modules/playwright/index.mjs';
import fs from 'fs';
const cams=JSON.parse(fs.readFileSync('camsF.json'));
const b=await chromium.launch({args:['--use-gl=swiftshader','--enable-unsafe-swiftshader']});const p=await b.newPage({viewport:{width:2000,height:1400}});
await p.route('**/three.min.js',r=>r.fulfill({path:'t3/node_modules/three/build/three.min.js',contentType:'text/javascript'}));await p.route('**/OrbitControls.js',r=>r.fulfill({path:'t3/node_modules/three/examples/js/controls/OrbitControls.js',contentType:'text/javascript'}));await p.route('**/fonts.googleapis.com/**',r=>r.fulfill({body:'',contentType:'text/css'}));
const errs=[];p.on('pageerror',e=>errs.push(e.message));
await p.goto('file://speaker3d/test.html');await p.waitForTimeout(3000);
for(const c of cams){await p.evaluate(c=>window.__cam(c),c);await p.waitForTimeout(300);
 const d=await p.evaluate(()=>document.getElementById('c').toDataURL('image/png'));fs.writeFileSync(`cmpF_model_${c.k}.png`,Buffer.from(d.split(',')[1],'base64'));}
console.log('errors',JSON.stringify(errs));await b.close();
