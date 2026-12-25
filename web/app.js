{
const $=i=>document.getElementById(i);
const T={b:['#dce3ff','#2b3ba6'],a:['#fbe3c4','#7a3e00'],v:['#e3defc','#4a2f96'],g:['#d3eedd','#0b5a33'],p:['#fadce9','#8b1650'],t:['#cdebf2','#0a5266']};
// left: lo que queda del ritmo, de 0 a 1; null, se ha pasado
const av=(x,y,r,ini,c,left,col)=>{const w=r*.1,R=r-w/2;return `<circle cx="${x}" cy="${y}" r="${R}" fill="none" stroke="${col[0]}" stroke-width="${w}"/><circle cx="${x}" cy="${y}" r="${R}" fill="none" pathLength="100" stroke="${left===null?col[2]:col[1]}" stroke-width="${w}" stroke-linecap="round" stroke-dasharray="${left===null?100:left*100} 200" transform="rotate(-90 ${x} ${y})"/><circle cx="${x}" cy="${y}" r="${r*.82}" fill="${T[c][0]}"/><text x="${x}" y="${y+r*.17}" text-anchor="middle" font-size="${r*.5}" font-weight="600" fill="${T[c][1]}">${ini}</text>`};
const L=['var(--track)','var(--acc)','var(--ring)'];
const one=(ini,c,left,n,sub,day,late)=>`<div class="p"><svg width="60" height="60" viewBox="0 0 60 60" aria-hidden="true">${av(30,30,29,ini,c,left,L)}</svg><div><b>${n}</b><small>${sub}</small></div>${day?`<em class="${late?'l':''}">${day}</em>`:''}</div>`;
const qs=new URLSearchParams(location.search).get('lang');
let lang=(()=>{try{const v=qs||localStorage.getItem('allo-lang');if(v==='en'||v==='es')return v}catch(e){}return /^es\b/i.test(navigator.language||'')?'es':'en'})();
const t=k=>I18N[lang][k]??I18N.en[k]??k;
let cur=1;
const draw=b=>{const bs=[...$('seg').querySelectorAll('button')];cur=bs.indexOf(b);for(const x of bs)x.setAttribute('aria-pressed',x===b);const D=+b.dataset.d,late=12>D;
$('people').innerHTML=one('MG','a',late?null:1-12/D,'Marta Gil',b.textContent,late?t('d12_late'):t('d12'),late)+one(t('dad_ini'),'b',null,t('dad'),t('every_week'),t('d23'),1)+one('NC','v',.87,'Nuria Campos',t('every_month'),t('d4'))+one('AS','g',.66,'Andrés Soto',t('every_3m'),t('d31'))};
$('seg').onclick=e=>{const b=e.target.closest('button');b&&draw(b)};
const I={w:'M4 4h7v7H4ZM13 4h7v7h-7ZM4 13h7v7H4ZM13 13h7v7h-7Z',f:'M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18ZM12 7.5a3 3 0 1 0 0 6 3 3 0 0 0 0-6ZM6.4 18.3c1.2-2 3.2-3.3 5.6-3.3s4.4 1.3 5.6 3.3',o:'M3.5 12.2V4.5a1 1 0 0 1 1-1h7.7l8.3 8.3a1.4 1.4 0 0 1 0 2l-6.2 6.2a1.4 1.4 0 0 1-2 0ZM8 8h.01',m:'M6 3a2.5 2.5 0 1 0 0 5 2.5 2.5 0 0 0 0-5ZM18 13.5a2.5 2.5 0 1 0 0 5 2.5 2.5 0 0 0 0-5ZM6 8v13M6 8c0 5 4 8 9.5 8',x:'M14 3H7a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V8ZM14 3v5h5M9.5 14h5v4h-5ZM10.5 14v-1.5a1.5 1.5 0 0 1 3 0V14',l:'M4.5 4h4v16h-4ZM10.5 4h4v16h-4ZM16 5.2l3.4-.9 3.1 15.2-3.4.9Z',r:'M12 3a9 9 0 1 0 9 9M12 7v5l3 2',n:'M7.5 4h9A2.5 2.5 0 0 1 19 6.5v11a2.5 2.5 0 0 1-2.5 2.5h-9A2.5 2.5 0 0 1 5 17.5v-11A2.5 2.5 0 0 1 7.5 4ZM8.5 9h7M8.5 13h4.5',c:'M4.5 20v-6.5A2.5 2.5 0 0 1 7 11h10a2.5 2.5 0 0 1 2.5 2.5V20ZM3 20h18M4.5 15.5c2.5 2 5 2 7.5 0 2.5 2 5 2 7.5 0M12 11V7.5M12 4v.5',b:'M6 16.5V11a6 6 0 0 1 12 0v5.5l1.5 1.5h-15ZM10 20.8h4',g:'M4 9h16v3.5H4ZM5.5 12.5V20h13v-7.5M12 9v11M12 9C9 9 7 7.8 7.5 5.8 8.2 3.5 11.5 4.5 12 9c.5-4.5 3.8-5.5 4.5-3.2C17 7.8 15 9 12 9Z',p:'M9 5.2a3.3 3.3 0 1 0 0 6.6 3.3 3.3 0 0 0 0-6.6ZM3 19c.5-3.5 2.8-5 6-5s5.5 1.5 6 5M15.5 5.5a3.3 3.3 0 0 1 0 6M17.5 14.3c2 .6 3.2 2.2 3.5 4.7',d:'M6.5 3.5H19v17H6.5A1.5 1.5 0 0 1 5 19V5a1.5 1.5 0 0 1 1.5-1.5ZM8.5 3.5v17M12 8.5h4',t:'M5 4h3.6l1.7 4.4-2.2 1.7a12 12 0 0 0 5.8 5.8l1.7-2.2L20 15.4V19a1.6 1.6 0 0 1-1.7 1.6A15.4 15.4 0 0 1 3.4 5.7 1.6 1.6 0 0 1 5 4Z',s:'M12 15V4M7.5 8.5 12 4l4.5 4.5M5 13v5.5A1.5 1.5 0 0 0 6.5 20h11a1.5 1.5 0 0 0 1.5-1.5V13',k:'M7 11h10a2 2 0 0 1 2 2v5a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2v-5a2 2 0 0 1 2-2ZM8.5 11V8a3.5 3.5 0 0 1 7 0v3'};
const render=()=>{
document.documentElement.lang=lang;
for(const e of document.querySelectorAll('[data-i18n]'))e.textContent=t(e.dataset.i18n);
for(const e of document.querySelectorAll('[data-i18n-aria]'))e.setAttribute('aria-label',t(e.dataset.i18nAria));
for(const e of document.querySelectorAll('[data-i18n-alt]'))e.alt=t(e.dataset.i18nAlt);
document.title=t('meta_title');document.querySelector('meta[name=description]').content=t('meta_desc');
const v=document.querySelector('video');if(v){v.poster=t('poster');if(v.getAttribute('src')!==t('video_src'))v.src=t('video_src')}
const lb=$('lang');lb.textContent=t('lang_btn');lb.setAttribute('aria-label',t('lang_aria'));lb.lang=lang==='en'?'es':'en';
draw($('seg').querySelectorAll('button')[cur]);
$('hist').innerHTML=one(t('dad_ini'),'b',null,t('dad'),t('d23_talk'),'')+[1,2,3].map(n=>`<div class="h"><b>${t('h'+n+'_t')}</b><time>${t('h'+n+'_d')}</time><small>${t('h'+n+'_s')}</small></div>`).join('');
$('bday').innerHTML=`<div class="p"><svg width="92" height="92" viewBox="0 0 60 60" aria-hidden="true"><circle cx="30" cy="30" r="30" fill="${T.p[0]}"/><text x="30" y="36" text-anchor="middle" font-size="17" font-weight="600" fill="${T.p[1]}">LF</text></svg><div><b>${t('bday_t')}</b><small>${t('bday_s')}</small></div></div><div class="acts" aria-hidden="true"><span>${t('act_call')}</span><span>${t('act_msg')}</span></div>`;
$('feat').innerHTML='rncbgpdtwfolmxsk'.split('').map(i=>`<li><svg width="30" height="30" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="${I[i]}"/></svg><div><b>${t('ft_'+i)}</b><span>${t('fd_'+i)}</span></div></li>`).join('');
};
$('lang').onclick=()=>{lang=lang==='en'?'es':'en';try{localStorage.setItem('allo-lang',lang)}catch(e){}
const u=new URL(location.href);if(lang==='es')u.searchParams.set('lang','es');else u.searchParams.delete('lang');history.replaceState(null,'',u);render()};
render();
}
