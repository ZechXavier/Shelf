"""Check entry prototype reflection contracts against a local OEM APK; never transmits APK data.
Usage: python3 tools/check_route2_entry_dex.py /path/to/OplusLauncher.apk
Verifies actual declared members (not DEX references) and inheritance. This is not runtime validation.
"""
from pathlib import Path
from zipfile import ZipFile
import struct, sys, hashlib


def declarations(data, *, typed_fields=False):
    def unpack(fmt, off): return struct.unpack_from('<'+fmt, data, off)
    def word(off): return unpack('I', off)[0]
    def uleb(off):
        n = 0
        for j in range(5):
            b = data[off]; off += 1; n |= (b & 127) << (7*j)
            if not b & 128: return n, off
        raise ValueError('bad uleb')
    ns, so, nt, to, np, po, nf, fo, nm, mo, nc, co = unpack('12I', 56)
    strings=[]
    for i in range(ns):
        off=uleb(word(so+4*i))[1]; strings.append(data[off:data.index(b'\0',off)].decode('utf-8','replace'))
    typ=[strings[word(to+4*i)] for i in range(nt)]; proto=[]
    for i in range(np):
        _,ret,p=unpack('III',po+12*i); params=[] if not p else [typ[unpack('H',p+4+2*j)[0]] for j in range(word(p))]
        proto.append('('+''.join(params)+')'+typ[ret])
    meth=[(strings[name],proto[sig]) for _,sig,name in (unpack('HHI',mo+8*i) for i in range(nm))]
    fields=[(strings[name],typ[field_type]) if typed_fields else strings[name]
            for _,field_type,name in (unpack('HHI',fo+8*i) for i in range(nf))]
    for i in range(nc):
        t,_,sup,_,_,_,p,_=unpack('8I',co+32*i); methods={}; fs={}
        if p:
            counts=[]
            for _ in range(4): n,p=uleb(p);counts.append(n)
            for k,count in enumerate(counts):
                idx=0
                for _ in range(count):
                    delta,p=uleb(p);acc,p=uleb(p);idx+=delta
                    if k<2: fs[fields[idx]]=acc
                    else: _,p=uleb(p); methods[meth[idx]]=acc
        yield typ[t],(None if sup==0xffffffff else typ[sup],methods,fs)


def has_public_method(classes, owner, name, descriptor, *, static=False):
    """Compare the complete DEX descriptor; a private overload or bridge is not evidence."""
    while owner in classes:
        parent, methods, _ = classes[owner]
        access = methods.get((name, descriptor))
        if access is not None and access & 0x0001 and not access & 0x0040:
            return bool(access & 0x0008) == static
        owner = parent
    return False


def exact_drawer_contracts(classes):
    state = 'Lcom/android/launcher3/statemanager/BaseState;'
    listener = 'Landroid/animation/Animator$AnimatorListener;'
    manager = 'Lcom/android/launcher3/statemanager/StateManager;'
    mode = 'Lcom/android/launcher/mode/LauncherModeManager;'
    controller = 'Lcom/android/launcher3/allapps/OplusAllAppsTransitionController;'
    required = [(manager, 'goToState', f'({state}ZJ{listener})V', False),
                (manager, 'isInStableState', f'({state})Z', False),
                (manager, 'getState', f'(){state}', False),
                (manager, 'getSequenceId', '()J', False),
                (manager, 'isInTransition', '()Z', False),
                (manager, 'isUserControlledAnimationActive', '()Z', False),
                (controller, 'isAllAppsExpanded', '()Z', False),
                (mode, 'getCurLauncherMode', '()Lcom/android/launcher/mode/LauncherMode;', False),
                (mode, 'getInstance', f'(){mode}', True)]
    required += [(mode, name, '()Z', False) for name in (
        'isChangingMode', 'isInDrawerMode', 'isStandardMode', 'isInSimpleMode',
    )]
    missing = [(owner, name, desc) for owner, name, desc, static in required
               if not has_public_method(classes, owner, name, desc, static=static)]
    return len(required), missing


def verify(apk):
    if hashlib.sha256(apk.read_bytes()).hexdigest() != 'af89139f18857f5c9e130cd492f08dc1a3e26b131aec74490432b2c590ac972e':
        raise ValueError('This contract is for the inspected 17.3.12 artifact only')
    with ZipFile(apk) as z: allclasses=dict(x for n in z.namelist() if n.endswith('.dex') for x in declarations(z.read(n)))
    structural = {
        'com/android/launcher/Launcher': 'dispatchTouchEvent(Landroid/view/MotionEvent;) onResume() getStateManager() getWorkspace() getAppsView() getAllAppsController() isWorkspaceLoading() isAllAppsViewInSelectState() getDragController()',
        'com/android/launcher3/statemanager/StateManager': 'onStateTransitionEnd(Lcom/android/launcher3/statemanager/BaseState;)',
        'com/android/launcher3/allapps/OplusLauncherAllAppsContainerView': 'getAppsForCategory() getCategoryRecyclerView() getAppsStore() showTabs() needShowCategoryTab() hasEnterSearchMode() hasEnterColorMode() switchToTab(I) getCurrentPage() updateCategoryTabVisibility(ZZ) :mAH searchBackgroundAnimationsRunning() isEnterColorModeAnimationRunning()',
        'com/android/launcher3/OplusWorkspace': 'getCurrentPage() getNextPage() getPanelCount() getPageCount() getScreenIdForPageIndex(I) getScrollForPage(I) isSwitchingState() isPageInTransition()',
        'com/android/launcher3/allapps/BaseAllAppsContainerView$AdapterHolder': ':mRecyclerView :adapter getAppsListInHolder()',
        'com/android/launcher3/allapps/BaseAllAppsAdapter$CategoryAdapterItem': ':viewType :itemInfoList',
        'com/android/launcher3/model/data/AppInfo': ':componentName :user :intent :mLimitedStart isNonInstalledApp()',
        'com/android/launcher3/allapps/OplusAllAppsStore': 'getApp(Lcom/android/launcher3/util/ComponentKey;)',
        'com/android/launcher3/util/ComponentKey': '<init>(Landroid/content/ComponentName;Landroid/os/UserHandle;)',
        'com/android/launcher3/AbstractFloatingView': 'getTopOpenView(Lcom/android/launcher3/views/ActivityContext;) getAnyCategory(Lcom/android/launcher3/views/ActivityContext;)',
    }
    bad=[]; n=0
    for owner, signatures in structural.items():
        for sig in signatures.split():
            cls='L'+owner+';'; found=False;n+=1
            while cls in allclasses and not found:
                parent,methods,fields=allclasses[cls]
                if sig.startswith(':'): found=sig[1:] in fields
                else: found=any(nm+desc[:desc.index(')')+1]==sig for nm,desc in methods)
                cls=parent
            if not found: bad.append(owner+'.'+sig)
    print(f'{n-len(bad)}/{n} native structural member contracts located')
    count, missing = exact_drawer_contracts(allclasses)
    print(f'{count-len(missing)}/{count} exact public drawer request contracts located')
    for member in bad:
        print('Missing:',member)
    for owner, method, descriptor in missing:
        print('Missing exact:',owner,method,descriptor)
    return not bad and not missing

if __name__=='__main__': sys.exit(0 if verify(Path(sys.argv[1])) else 1)
