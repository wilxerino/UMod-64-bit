"""Declutter Piano Tiles 2 3.1.0.1132 (arm64): the UI factory (0xccc53c, switch on UI id) returns
nullptr for promotional / ad / purchase widgets, exactly as it already does for unknown ids.
Each case is `bl create; mov x19, x0; b end`; the bl becomes `mov x0, xzr`.

usage: python3 -I patch_declutter.py IN.so OUT.so
"""
import sys, struct

MOV_X0_XZR = 0xAA1F03E0
# id: (address of `bl create`, create function, what it is)
DISABLE = {
    # popups
    4203: (0xCCFA80, 0xCCA6E0, "UIDialogDailyTask  daily mission screen"),
    4263: (0xCCFB40, 0xCCBA78, "UICheckInLayer     daily check-in"),
    4114: (0xCCF2DC, 0xCC48D8, "UIFirstCharge      first-purchase offer"),
    4113: (0xCCF2D0, 0xCC4840, "UIMoreDiamond      buy/earn diamonds"),
    4121: (0xCCF338, 0xCC4710, "UIWallAdReward     offer-wall ad reward"),
    4135: (0xCCF4C4, 0xCC5848, "UIDialogOpenAD_New open-ad dialog"),
    4118: (0xCCF350, 0xCC4970, "UIRecomend         recommendation popup"),
    2080: (0xCCF584, 0xCC7A08, "UIMoreGame         cross-promotion"),
    4162: (0xCCF5C0, 0xCC6310, "UIDialogTimedActivity timed event popup"),
    4199: (0xCCFA50, 0xCCA32C, "UIStoreTimeGift    timed shop gift"),
    4257: (0xCCFAA4, 0xCCA810, "UIDailyTaskGift    daily task chest"),
    4177: (0xCCF620, 0xCC6278, "UIDialogMisssionRecommend"),
    # home / list cards
    8208: (0xCCEDA4, 0xCC2C34, "ItemVideo          free-with-ad card"),
    8253: (0xCCF030, 0xCC2644, "ItemHallVideo      hall ad card"),
    8279: (0xCCF144, 0xCC4D98, "ItemADOpen"),
    8280: (0xCCF150, 0xCC4E30, "ItemOtherAD"),
    8281: (0xCCF15C, 0xCC37A0, "ItemPromotion"),
    8302: (0xCCF788, 0xCC82F0, "ItemClearAD        remove-interstitial offer"),
    8236: (0xCCEF44, 0xCC247C, "ItemFirstCharge    first-charge offer"),
    8239: (0xCCEF68, 0xCC63A8, "ItemBuyDiamond"),
    8276: (0xCCF548, 0xCC3838, "ItemVip            VIP songs card"),
    8286: (0xCCF198, 0xCC3968, "ItemNewVipMusic"),
    8261: (0xCCF09C, 0xCCAE00, "ItemVipGo"),
    8316: (0xCCF980, 0xCC94EC, "ItemSelectionTask  event fragments card"),
    8321: (0xCCF9FC, 0xCC9584, "ItemTaskBuyCard    fragment shop"),
    8318: (0xCCF9B0, 0xCC96B4, "ItemPayMusic       try/buy song cards"),
    8254: (0xCCF03C, 0xCC26DC, "ItemHomeVideoUnlockMusic"),
    8260: (0xCCF090, 0xCCB190, "ItemBuyAWSong"),
    8310: (0xCCF814, 0xCC8708, "ItemSongPush"),
    8298: (0xCCF59C, 0xCC7AA0, "ItemMoreGame"),
    8323: (0xCCFA98, 0xCCA778, "ItemCardDailyTask  daily task card"),
    8299: (0xCCF6BC, 0xCC70C0, "ItemWeekActivityLock   weekly event card"),
    8300: (0xCCF6C8, 0xCC7158, "ItemWeekActivityUnlock weekly event card"),
    8234: (0xCCEF2C, 0xCC234C, "ItemTaskInvite"),
    8235: (0xCCEF38, 0xCC23E4, "ItemTaskInviteDiamond"),
    8267: (0xCCF0CC, 0xCC33EC, "ItemRankInviteDiamond"),
    8216: (0xCCEE04, 0xCC2184, "ItemInviteFriends"),
    8283: (0xCCF174, 0xCC57B0, "ItemHomeWechatPublic"),
    # home-only shortcuts to Hall modes (modes stay in the Hall tab)
    8256: (0xCCF06C, 0xCC29D4, "ItemHomeHallView"),
    8258: (0xCCF078, 0xCC293C, "ItemHomeHallPlay   pianist challenge card"),
}

# JNI "canShow..." ad/promo queries (bool wrappers: stp x29,x30; mov x29,sp; ...) -> `mov w0, #0; ret`
PROLOGUE, RET_FALSE = (0xA9BF7BFD, 0x910003FD), (0x52800000, 0xD65F03C0)
NEVER_SHOW = {
    0x673E68: "canShowResultCard        result-screen remove-ads / promo card",
    0x673BF4: "canShowResultSmallVideo  result-screen watch-ad button",
    0x673BC8: "canShowSettingSmallVideo settings watch-ad button",
    0x673D2C: "canShowBanner            banner ads",
    0x673E20: "canShowInsertScreen      interstitial ads",
    0x673DAC: "canShowOpenScreen        splash ads",
}

# void calls that build promo nodes -> nop
NOP, NOP_CALLS = 0xD503201F, {
    0x978E18: (0x97784C, "UINewGuideResult: result-screen 'Remove interstitial / Buy' card"),
    0xDA3C7C: (0xDB0CF0, "UIResult: result-screen 'Remove interstitial / Buy' card"),
}


def bl_target(word, va):
    assert word >> 26 == 0b100101, f"{va:#x}: not a bl ({word:#010x})"
    imm = word & 0x3FFFFFF
    if imm & 0x2000000: imm -= 1 << 26
    return va + imm * 4


def main(src, dst):
    f = bytearray(open(src, "rb").read())
    for cid, (at, fn, what) in DISABLE.items():
        word = struct.unpack_from("<I", f, at)[0]  # .text is identity-mapped (file offset == vaddr)
        if word == MOV_X0_XZR:
            print(f"{cid}: already disabled"); continue
        assert bl_target(word, at) == fn, f"{cid}: bl at {at:#x} targets {bl_target(word, at):#x}, expected {fn:#x}"
        struct.pack_into("<I", f, at, MOV_X0_XZR)
        print(f"{cid}: {at:#x} disabled  {what}")
    for at, what in NEVER_SHOW.items():
        words = struct.unpack_from("<II", f, at)
        if words == RET_FALSE: continue
        assert words == PROLOGUE, f"{at:#x}: unexpected prologue {words}"
        struct.pack_into("<II", f, at, *RET_FALSE)
        print(f"{at:#x}: returns false  {what}")
    for at, (fn, what) in NOP_CALLS.items():
        word = struct.unpack_from("<I", f, at)[0]
        if word == NOP: continue
        assert bl_target(word, at) == fn, f"{at:#x}: expected bl {fn:#x}"
        struct.pack_into("<I", f, at, NOP)
        print(f"{at:#x}: call removed  {what}")
    open(dst, "wb").write(f)


main(*sys.argv[1:3])
