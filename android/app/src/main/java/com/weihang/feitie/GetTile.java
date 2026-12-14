package com.weihang.feitie;

public class GetTile extends TileBase {
    @Override protected String action() { return SendActivity.ACT_GET; }
    @Override protected int requestCode() { return 2; }
}
