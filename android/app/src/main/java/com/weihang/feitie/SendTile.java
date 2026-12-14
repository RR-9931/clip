package com.weihang.feitie;

public class SendTile extends TileBase {
    @Override protected String action() { return SendActivity.ACT_SEND_CLIP; }
    @Override protected int requestCode() { return 1; }
}
