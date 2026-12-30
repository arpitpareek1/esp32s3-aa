// Written for MotoNav.
package com.motonav.link.aa

import com.google.protobuf.Message
import com.motonav.link.aa.proto.Input

/** A key going down or up on the head unit's input channel (KEYCODE values of android.view.KeyEvent). */
class KeyReport(keycode: Int, down: Boolean) :
    AapMessage(Channel.ID_INP, Input.MsgType.EVENT_VALUE, makeProto(keycode, down)) {
    companion object {
        private fun makeProto(keycode: Int, down: Boolean): Message =
            Input.InputReport.newBuilder()
                .setTimestamp(System.nanoTime())
                .setKeyEvent(
                    Input.KeyEvent.newBuilder().addKeys(
                        Input.Key.newBuilder().setKeycode(keycode).setDown(down).setMetastate(0).setLongpress(false),
                    ),
                ).build()
    }
}

/** One notch of the rotary wheel: +1 next, -1 previous. */
class RotaryReport(delta: Int) :
    AapMessage(Channel.ID_INP, Input.MsgType.EVENT_VALUE, makeProto(delta)) {
    companion object {
        private fun makeProto(delta: Int): Message =
            Input.InputReport.newBuilder()
                .setTimestamp(System.nanoTime())
                .setRelativeEvent(
                    Input.RelativeEvent.newBuilder().addData(
                        Input.RelativeEvent_Rel.newBuilder().setKeycode(ServiceDiscoveryResponse.KEY_SCROLL_WHEEL).setDelta(delta),
                    ),
                ).build()
    }
}

/** One finger on the announced touch screen (800x480 video coordinates): action 0 = down, 1 = up, 2 = move. */
class TouchReport(action: Int, x: Int, y: Int) :
    AapMessage(Channel.ID_INP, Input.MsgType.EVENT_VALUE, makeProto(action, x, y)) {
    companion object {
        private fun makeProto(action: Int, x: Int, y: Int): Message =
            Input.InputReport.newBuilder()
                .setTimestamp(System.currentTimeMillis() * 1000) // wall-clock microseconds, as the open-source head units send touches
                .setTouchEvent(
                    Input.TouchEvent.newBuilder()
                        .addPointerData(Input.TouchEvent.Pointer.newBuilder().setX(x).setY(y).setPointerId(0))
                        .setActionIndex(0)
                        .setAction(Input.TouchEvent.PointerAction.forNumber(action)),
                ).build()
    }
}
