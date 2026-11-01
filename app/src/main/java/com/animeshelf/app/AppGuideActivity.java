package com.animeshelf.app;
import android.os.Bundle;
import android.widget.*;
/** Local, offline help; rules describe the current storage model. */
public final class AppGuideActivity extends BaseGalleryActivity {
 void entry(LinearLayout body,String title,String text){body.addView(SettingsUi.section(this,title));body.addView(SettingsUi.note(this,text));SettingsUi.divider(body);}
 @Override public void onCreate(Bundle state){Ui.prepare(this);super.onCreate(state);LinearLayout page=new LinearLayout(this);page.setOrientation(LinearLayout.VERTICAL);page.setFitsSystemWindows(true);page.addView(SettingsUi.toolbar(this,"APP 指南"));ScrollView scroll=new ScrollView(this);LinearLayout body=new LinearLayout(this);body.setOrientation(LinearLayout.VERTICAL);scroll.addView(body);page.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
 entry(body,"图库与扫描","先在设置中开启统一文件授权，再扫描图库。扫描会检查同目录的同名 XMP，将外部标注刷新到图库；未保存的图库改动与外部数据不一致时，保留冲突供你核对。缩略图是缓存，清理后会按需生成。");
 entry(body,"元数据：图库记录与 XMP","标签、评分和收藏先记录在图库中，修改后不会立即写入文件。点击保存元数据，才将这些标注保存到图片旁的同名 .xmp 文件，例如 photo.jpg 对应 photo.xmp；也支持已有的 photo.jpg.xmp。外部标注文件使用 XMP，不导入普通 .xml 文件。不会把这些标注直接写入原图片。");
 entry(body,"待保存与冲突处理","在设置中查看待保存项目与外部 XMP 冲突。保存全部需要确认。冲突需先比较图库数据和外部数据，再选择保留哪一份；处理后仍留在当前页面。保存过程有记录，中断后可在待保存页面继续处理，失败原因直接显示在项目中。");
 entry(body,"移动、复制与重命名","移动和复制会将已有的关联 XMP 原样随图片一起处理，不因为搬运而重新生成或改写元数据；没有 XMP 时只处理图片。图库中尚未保存的标注仍需另行保存。重命名也同步调整关联 XMP 名称，并保留图片修改时间。目标重名时不覆盖，失败详情见文件任务。确认文件操作后可返回原页面等待提示，成功的移动／复制会退出多选。");
 entry(body,"选择目标文件夹","平铺视图选择文件夹后点击确认；嵌套视图可进入空目录，切换显示所有文件夹或只显示含图像的文件夹。应用会记住视图和显示选项。底部路径可逐级跳转，白色高亮的一级是实际目标，后面的历史路径不代表当前目标。新建目录先选父目录再输入名称；新建空目录只在本次平铺选择中临时显示，下次平铺视图仍只显示有媒体的目录。");
 entry(body,"单文件与批量重命名","选择一张图片时直接输入新名称，原扩展名保留；选择多张时进入批量重命名，设置模板、计数起点、步长和补零位数。先预览名称和冲突，再确认执行。变量可从右上角菜单插入；单文件输入框中的花括号按普通字符处理，批量模板中的花括号代表变量。");
 entry(body,"哪些内容不在 XMP 中","相册名称与图片索引、智能相册规则、标签组关系、各模块排序与显示设置属于图库数据，不能仅靠 XMP 还原。相机参数、尺寸等技术信息来自媒体文件。标签组是组织标签的方式，不会写进每张图片的 XMP。");
 entry(body,"备份与恢复","相册备份用于普通／智能相册及其成员索引、规则和相册排序。整个 APP 的图库备份还包含图库记录、标签、标签组和设置，可选择是否包括缩略图缓存。两种备份都不包括原图片和外部 XMP，请另行备份这些文件。还原后会核对图片身份，无法关联的成员会跳过并报告；智能相册按规则重新筛选。");
 entry(body,"文件任务、删除与滑动","移动、复制等操作会记录到文件任务与未完成项目，中断后可手动继续或恢复，不自动跳转到任务页。删除成功／失败会短暂提示；回收站中的图片可恢复或永久删除。大图左右短滑即可换图，双指缩放时不切图，首尾不会越界。");
 setContentView(page);Ui.blueChrome(this,page);}
}
