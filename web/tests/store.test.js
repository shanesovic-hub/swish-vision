const fs=require('node:fs'),path=require('node:path'),assert=require('node:assert/strict'),vm=require('node:vm');
const file=p=>fs.readFileSync(path.join(__dirname,'../public',p),'utf8');
const home=file('index.html'),policy=file('privacy.html'),deletion=file('delete-account.html');
const js=Array.from(home.matchAll(/<script(?![^>]*src)[^>]*>([\s\S]*?)<\/script>/g),m=>m[1]).join('\n');
new vm.Script(js);
assert(!home.includes('script.google.com')&&!js.includes('captureLeadData')&&!home.includes('inp-phone')&&!home.includes('inp-email'));
for (const page of ['auth-screen','profile','signup','parent-view']) {
 const i=home.indexOf('id="'+page+'"');
 assert(i>0,page);
 const section=home.slice(i).split('<!-- =====')[0];
 for (const url of ['/privacy.html','/delete-account.html']) assert(section.includes('href="'+url+'"'),page+' '+url);
}
const addr='houseofswishbasketball@gmail.com';
assert(policy.includes(addr)&&deletion.includes('mailto:'+addr+'?subject=Delete%20my%20Swish%20Quest%20account'));
assert(!deletion.includes('<script')&&!policy.includes('<script'));
assert(home.includes('href="/apple-touch-icon.png"'));
for(const icon of JSON.parse(file('manifest.webmanifest')).icons.concat([{src:'apple-touch-icon.png',sizes:'180x180'}])){
 const buf=fs.readFileSync(path.join(__dirname,'../public',icon.src));
 assert.equal(buf.readUInt32BE(16)+'x'+buf.readUInt32BE(20),icon.sizes);
}
function fn(name) {
 const m=js.match(new RegExp('\\n  (?:async )?function '+name+'\\([\\s\\S]+?\\n  }'));
 assert(m,name);return m[0];
}
let screen='',alerts=0,saves=0;
const fields={'inp-name':{value:'Ace'},'inp-grade':{value:'5th-6th'},'inp-consent':{checked:false}};
const ctx=vm.createContext({VALIDATION:{MAX_NAME_LENGTH:22},document:{getElementById:x=>fields[x]},alert:()=>alerts++,showScreen:id=>screen=id,sanitizeHTML:s=>s,todayStr:()=>'2026-12-21',_activeProfileId:'demo',saveState:()=>saves++,getFirebaseUser:()=>{throw Error('Cloud operation')}});
vm.runInContext(['defaultState','submitSignup','updateLeaderboardEntry','syncLeaderboardFromHistory','notifyFriendsOfSession'].map(fn).join('\n')+'\nfunction legacyGoals(){return {}};var state=defaultState();submitSignup()',ctx);
assert.equal(alerts,1);assert.equal(saves,0);
fields['inp-consent'].checked=true;ctx.submitSignup();
assert.equal(saves,1);assert.equal(screen,'meet-coach');assert.equal(ctx.state.player.name,'Ace');
assert.deepEqual(Object.keys(ctx.state.player).sort(),['grade','joinDate','name']);
assert.equal(ctx.state.parentControls.visibility,'nobody');assert.equal(ctx.state.parentControls.allowRequests,false);
Promise.all([ctx.updateLeaderboardEntry(20,15,5),ctx.syncLeaderboardFromHistory(),ctx.notifyFriendsOfSession(20,15)]).then(()=>console.log('PASS page links, icons, consent, data minimization and private player defaults')).catch(e=>{console.error(e);process.exitCode=1});
