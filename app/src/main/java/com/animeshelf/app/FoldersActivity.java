package com.animeshelf.app;
import android.os.Bundle;
import android.content.Intent;
public class FoldersActivity extends BaseGalleryActivity{
 @Override public void onCreate(Bundle saved){super.onCreate(saved);startActivity(new Intent(this,MainActivity.class).putExtra("section",3).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP));finish();}
}
