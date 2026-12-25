package com.gemini.deskpet

enum class HeadAccessory(val label: String) {
    NONE("无"),
    CROWN("小皇冠"),
    WITCH_HAT("魔法帽"),
    SPROUT("小草芽"),
    HALO("天使环"),
    HEADPHONES("耳机"),
    BOW("蝴蝶结")
}

enum class FaceAccessory(val label: String) {
    NONE("无"),
    SUNGLASSES("墨镜"),
    BLUSH("腮红")
}

enum class NeckAccessory(val label: String) {
    NONE("无"),
    SCARF("红围巾"),
    BELL("铃铛圈"),
    BOWTIE("领结")
}

data class PetAccessories(
    val head: HeadAccessory = HeadAccessory.NONE,
    val face: FaceAccessory = FaceAccessory.NONE,
    val neck: NeckAccessory = NeckAccessory.NONE
)
