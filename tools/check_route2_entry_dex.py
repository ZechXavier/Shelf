"""Check entry prototype reflection contracts against a local OEM APK; never transmits APK data.
Usage: python3 tools/check_route2_entry_dex.py /path/to/OplusLauncher.apk
Verifies actual declared members (not DEX references) and inheritance. This is not runtime validation.
"""
from pathlib import Path
from zipfile import ZipFile
import struct, sys, hashlib


def declarations(data):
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
    fields=[strings[unpack('HHI',fo+8*i)[2]] for i in range(nf)]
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
    assert hashlib.sha256(apk.read_bytes()).hexdigest()=='af89139f18857f5c9e130cd492f08dc1a3e26b131aec74490432b2c590ac972e', 'This contract is for the inspected 17.3.12 artifact only'
    with ZipFile(apk) as z: allclasses=dict(x for n in z.namelist() if n.endswith('.dex') for x in declarations(z.read(n)))
    names={'A':'com/android/launcher/Launcher','B':'com/android/launcher3/Launcher','S':'com/android/launcher3/LauncherState','M':'com/android/launcher3/statemanager/StateManager','C':'com/android/launcher3/allapps/OplusLauncherAllAppsContainerView','R':'com/android/launcher3/anim/AnimatorPlaybackController','W':'com/android/launcher3/OplusWorkspace','T':'com/android/launcher3/allapps/AllAppsTransitionController','G':'com/android/launcher3/statemanager/StateManager$AnimationState','H':'com/android/launcher3/states/StateAnimationConfig','K':'com/android/launcher/mode/LauncherModeManager','V':'com/android/launcher3/AbstractFloatingView','D':'com/android/launcher3/allapps/BaseAllAppsContainerView$AdapterHolder','P':'com/android/launcher3/allapps/BaseAllAppsAdapter$CategoryAdapterItem','I':'com/android/launcher3/model/data/AppInfo','O':'com/android/launcher3/allapps/OplusAllAppsStore','Y':'com/android/launcher3/util/ComponentKey'}
    required={
        'A':'dispatchTouchEvent(Landroid/view/MotionEvent;) onResume() getStateManager() getWorkspace() getAppsView() getAllAppsController() isWorkspaceLoading() isAllAppsViewInSelectState() getDragController()',
        'S':'getVerticalProgress(Lcom/android/launcher3/Launcher;) getTransitionDuration(Landroid/content/Context;Z)',
        'M':'createAnimationToNewWorkspace(Lcom/android/launcher3/statemanager/BaseState;Lcom/android/launcher3/states/StateAnimationConfig;) isInStableState(Lcom/android/launcher3/statemanager/BaseState;) isInTransition() getState() :mConfig',
        'C':'getAppsForCategory() getCategoryRecyclerView() getAppsStore() showTabs() needShowCategoryTab() hasEnterSearchMode() hasEnterColorMode() switchToTab(I) getCurrentPage() updateCategoryTabVisibility(ZZ) :mAH searchBackgroundAnimationsRunning() isEnterColorModeAnimationRunning()',
        'W':'getCurrentPage() getNextPage() getPanelCount() getPageCount() getScreenIdForPageIndex(I) isSwitchingState()',
        'R':'getTarget() setPlayFraction(F) getProgressFraction() start() dispatchOnStart()',
        'T':':mAppsView getProgress()', 'G':':currentAnimation :playbackController :targetState :multiAnimatorSet :mDisallowReset reset()', 'H':':duration',
        'D':':mRecyclerView :adapter getAppsListInHolder()', 'P':':viewType :itemInfoList',
        'I':':componentName :user :intent :mLimitedStart isNonInstalledApp()',
        'O':'getApp(Lcom/android/launcher3/util/ComponentKey;)',
        'Y':'<init>(Landroid/content/ComponentName;Landroid/os/UserHandle;)',
        'K':'getInstance() isStandardMode() isInDrawerMode()','V':'getTopOpenView(Lcom/android/launcher3/views/ActivityContext;) getAnyCategory(Lcom/android/launcher3/views/ActivityContext;)'}
    bad=[]; n=0
    for key, signatures in required.items():
        for sig in signatures.split():
            cls='L'+names[key]+';'; found=False;n+=1
            while cls in allclasses and not found:
                parent,methods,fields=allclasses[cls]
                if sig.startswith(':'): found=sig[1:] in fields
                else: found=any(nm+desc[:desc.index(')')+1]==sig for nm,desc in methods)
                cls=parent
            if not found: bad.append(key+'.'+sig)
    print(f'{n-len(bad)}/{n} native structural member contracts located')
    count, missing = exact_drawer_contracts(allclasses)
    print(f'{count-len(missing)}/{count} exact public drawer request contracts located')
    for member in bad:
        print('Missing:',member)
    for owner, method, descriptor in missing:
        print('Missing exact:',owner,method,descriptor)
    return not bad and not missing

if __name__=='__main__': sys.exit(0 if verify(Path(sys.argv[1])) else 1)
