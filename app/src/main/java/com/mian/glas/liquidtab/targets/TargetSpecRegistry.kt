package com.mian.glas.liquidtab.targets

internal object TargetSpecRegistry {
 val all=listOf(com.mian.glas.liquidtab.hook.adapters.amap.targetSpec,
com.mian.glas.liquidtab.hook.adapters.xianyu.targetSpec,
com.mian.glas.liquidtab.hook.adapters.youtube.targetSpec,
com.mian.glas.liquidtab.hook.adapters.xjtu.targetSpec,
com.mian.glas.liquidtab.hook.adapters.zhihu.targetSpec,
com.mian.glas.liquidtab.hook.adapters.cainiao.targetSpec,
com.mian.glas.liquidtab.hook.adapters.qqmusic.targetSpec,
com.mian.glas.liquidtab.hook.adapters.meituan_main.targetSpec,
com.mian.glas.liquidtab.hook.adapters.douyin.targetSpec,
com.mian.glas.liquidtab.hook.adapters.netease.targetSpec)
 val byKey=all.associateBy(TargetSpec::key)
}
