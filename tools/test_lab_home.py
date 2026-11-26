import unittest
from unittest.mock import patch
from check_lab_home import Lab, Sample, focused, resumed, evaluate, canonical, last_presented, layer_for, Inconclusive

C = 'com.android.launcher/.Launcher'
H = (0,canonical(C)); M = (0,canonical('dev.roy.applibrary/.SettingsActivity'))
I = ('10','800'); start=Sample(I,M,M); end=Sample(I,H,H)

class LabHomeTest(unittest.TestCase):
    def test_does_not_equate_heartbeat_with_window(self):
        self.assertNotEqual('home_intent_handoff_observed',evaluate(start,start,start,M,H,1,2))
    def test_same_window_and_fresh_presentation(self):
        self.assertEqual('home_intent_handoff_observed',evaluate(start,end,end,M,H,1,2))
        self.assertEqual('no_fresh_home_frame',evaluate(start,end,end,M,H,2,2))
    def test_switch_user_focus_or_restart_invalidates_result(self):
        for sample in [Sample(I,(10,H[1]),H),Sample(I,H,M),Sample(('10','801'),H,H)]:
            self.assertNotEqual('home_intent_handoff_observed',evaluate(start,end,sample,M,H,1,2))
    def test_parse_exact_components(self):
        self.assertEqual(H,focused('mTopFocusedDisplayId=0\n mCurrentFocus=Window{abc u0 '+C+'}'))
        self.assertEqual(H,resumed('topResumedActivity=ActivityRecord{123 u0 '+C+' t13}'))
        with self.assertRaises(Inconclusive): focused('mTopFocusedDisplayId=0\n mFocusedApp=ActivityRecord{abc u0 '+C+'}')
    def test_ignore_splash_task_leash_and_embedded_layer(self):
        layer=C+'(BLAST)#41'; names='Splash Screen '+layer+'\n'+'SurfaceView['+C+'](BLAST)#30\n'+layer
        self.assertEqual(layer,layer_for(names,H[1]))
        with self.assertRaises(Inconclusive): layer_for(names+'\n'+C+'(BLAST)#42',H[1])
    def test_pending_or_null_frame_not_a_presentation(self):
        self.assertEqual(0,last_presented('16666666\n0 0 0\n100 9223372036854775807 102'))
        self.assertEqual(105,last_presented('16666666\n100 105 102'))
    def test_not_in_shelf_never_sends_home(self):
        lab=Lab('fixture'); commands=[]
        def sh(*args,**kwargs):
            commands.append(args);return '0' if args[0]=='am' else C
        with patch.object(lab,'sh',side_effect=sh),patch.object(lab,'sample',return_value=end),self.assertRaises(Inconclusive): lab.run()
        self.assertFalse(any(x[:2]==('am','start') for x in commands))
    def test_manual_observation_and_intent_have_distinct_side_effects(self):
        for manual in (False,True):
            with self.subTest(manual=manual):
                commands=[]; ticks=iter((10,20)); lab=Lab('fixture')
                def sh(*args,**kwargs):
                    commands.append(args)
                    if args[:2]==('am','get-current-user'): return '0'
                    if args[0]=='cmd': return C
                    if args[:2]==('am','start'): return 'Status: ok\n'.strip()
                    if args[-1]=='--list': return C+'(BLAST)#41'
                    if '--latency' in args: return '16666666'+chr(10)+'1 '+str(next(ticks))+' 2'
                    raise AssertionError(args)
                with patch.object(lab,'sh',side_effect=sh),patch.object(lab,'sample',side_effect=[start,end,end]),patch('builtins.input'),patch('time.sleep'):
                    self.assertEqual('home_intent_handoff_observed',lab.run(manual=manual))
                self.assertEqual(0 if manual else 1,sum(x[:2]==('am','start') for x in commands))

    def test_ambiguous_launch_never_retries(self):
        lab=Lab('fixture');commands=[]
        def sh(*args,**kwargs):
            commands.append(args)
            if args[:2]==('am','get-current-user'): return '0'
            if args[0]=='cmd': return C
            if args[0]=='dumpsys': return 'layer'
            raise Inconclusive('adb_unavailable_or_timeout')
        with patch.object(lab,'sh',side_effect=sh),patch.object(lab,'sample',return_value=start),self.assertRaises(Inconclusive): lab.run()
        self.assertEqual(1,sum(x[:2]==('am','start') for x in commands))
