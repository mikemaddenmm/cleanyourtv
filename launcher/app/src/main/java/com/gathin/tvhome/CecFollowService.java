package com.gathin.tvhome;

import android.accessibilityservice.AccessibilityService;
import android.view.accessibility.AccessibilityEvent;

/**
 * Hosts CecFollow. No accessibility events and no key filtering (xml/cec_follow_service.xml): the binding only
 * keeps the launcher's process alive and lets it open an input from the background.
 * Opt-in: CEC_FOLLOW_SERVICE=1 build-and-install.sh.
 */
public class CecFollowService extends AccessibilityService {
    private CecFollow follow;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        if (follow == null) follow = CecFollow.start(this);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public void onDestroy() {
        if (follow != null) follow.stop();
        follow = null;
        super.onDestroy();
    }
}
