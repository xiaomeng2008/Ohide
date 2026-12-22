package com.mfxiao.wxhelper.lsp.hook.hide

import android.os.Process
import android.system.Os
import android.system.OsConstants
import android.util.Base64
import java.io.File
import java.io.FileInputStream
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec

/**
 * Zygisk 伴生模块双向绑定校验器。
 *
 * 使用非对称 `SHA256withRSA`（RSA-2048）私钥对 `<mode>:<nonce>:<pid>` 签名，伴生模块侧仅内置
 * 公钥模数 `N` 进行验签。即使微信或第三方反编译伴生模块 `.so`，也无法伪造合法签名来探测接口；
 * 对一切未授权调用均返回 `ENOENT`，表现与接口不存在完全一致。
 */
object ZygiskBindingVerifier {

    private const val VIRTUAL_PREFIX = "/proc/self/wxhb/"
    private const val MODE_BIND = "b"
    private const val MODE_STATUS = "s"

    private val random = SecureRandom()

    // RSA-2048 PKCS#8 私钥（按字节 XOR 掩码存放，仅在进程内按需还原签名，不出现在伴生模块中）。
    private val encPrivKey = byteArrayOf(
        0x04.toByte(), 0xFE.toByte(), 0xAD.toByte(), 0xF4.toByte(), 0x46.toByte(), 0x4D.toByte(), 0x2C.toByte(), 0x5F.toByte(),
        0xF9.toByte(), 0x89.toByte(), 0x9C.toByte(), 0x99.toByte(), 0x4C.toByte(), 0x23.toByte(), 0x9F.toByte(), 0xA3.toByte(),
        0xBB.toByte(), 0x86.toByte(), 0xED.toByte(), 0xF5.toByte(), 0xC2.toByte(), 0x25.toByte(), 0x79.toByte(), 0x8E.toByte(),
        0x2C.toByte(), 0x9F.toByte(), 0x9E.toByte(), 0x40.toByte(), 0x3F.toByte(), 0x6E.toByte(), 0x72.toByte(), 0xB4.toByte(),
        0x23.toByte(), 0xBD.toByte(), 0x9A.toByte(), 0x59.toByte(), 0xF5.toByte(), 0x8B.toByte(), 0xC2.toByte(), 0x80.toByte(),
        0xC3.toByte(), 0x1A.toByte(), 0x07.toByte(), 0x6B.toByte(), 0x78.toByte(), 0xAB.toByte(), 0xCF.toByte(), 0x19.toByte(),
        0x68.toByte(), 0xA3.toByte(), 0x84.toByte(), 0x1F.toByte(), 0x6F.toByte(), 0xF5.toByte(), 0xA4.toByte(), 0x46.toByte(),
        0x3D.toByte(), 0x43.toByte(), 0xFF.toByte(), 0xE4.toByte(), 0x2B.toByte(), 0xA6.toByte(), 0x38.toByte(), 0x0B.toByte(),
        0x27.toByte(), 0xF8.toByte(), 0x95.toByte(), 0x52.toByte(), 0x67.toByte(), 0xBF.toByte(), 0x66.toByte(), 0x62.toByte(),
        0x10.toByte(), 0x85.toByte(), 0x0F.toByte(), 0xBA.toByte(), 0x3C.toByte(), 0x63.toByte(), 0xA6.toByte(), 0xA9.toByte(),
        0x30.toByte(), 0x38.toByte(), 0x7A.toByte(), 0xD4.toByte(), 0x0B.toByte(), 0x85.toByte(), 0x22.toByte(), 0x4F.toByte(),
        0xE9.toByte(), 0x16.toByte(), 0x62.toByte(), 0xA3.toByte(), 0x32.toByte(), 0xDA.toByte(), 0x74.toByte(), 0x19.toByte(),
        0x15.toByte(), 0xB3.toByte(), 0xA0.toByte(), 0xD4.toByte(), 0xE9.toByte(), 0x4D.toByte(), 0xCE.toByte(), 0x54.toByte(),
        0xAF.toByte(), 0xEE.toByte(), 0x82.toByte(), 0x21.toByte(), 0x74.toByte(), 0xAD.toByte(), 0xBF.toByte(), 0xB3.toByte(),
        0x67.toByte(), 0x38.toByte(), 0xA2.toByte(), 0xE9.toByte(), 0x0E.toByte(), 0xA8.toByte(), 0xE2.toByte(), 0x3A.toByte(),
        0xD3.toByte(), 0xCF.toByte(), 0xD1.toByte(), 0xFB.toByte(), 0xA5.toByte(), 0xFD.toByte(), 0x09.toByte(), 0xFD.toByte(),
        0x12.toByte(), 0x1C.toByte(), 0xDD.toByte(), 0x36.toByte(), 0x35.toByte(), 0x8D.toByte(), 0x9E.toByte(), 0x00.toByte(),
        0x5D.toByte(), 0x0B.toByte(), 0x7D.toByte(), 0x11.toByte(), 0xAF.toByte(), 0x3A.toByte(), 0x29.toByte(), 0x8B.toByte(),
        0x30.toByte(), 0xB0.toByte(), 0x99.toByte(), 0x8D.toByte(), 0x9D.toByte(), 0x47.toByte(), 0x52.toByte(), 0xE3.toByte(),
        0x24.toByte(), 0x3E.toByte(), 0xD0.toByte(), 0xCD.toByte(), 0xE7.toByte(), 0x1D.toByte(), 0xEF.toByte(), 0xDE.toByte(),
        0x9B.toByte(), 0x95.toByte(), 0x8E.toByte(), 0xE3.toByte(), 0x34.toByte(), 0x61.toByte(), 0x70.toByte(), 0xBF.toByte(),
        0x81.toByte(), 0xB1.toByte(), 0x9C.toByte(), 0xB5.toByte(), 0xF7.toByte(), 0x1B.toByte(), 0x2A.toByte(), 0x01.toByte(),
        0xF6.toByte(), 0x1A.toByte(), 0xBD.toByte(), 0x48.toByte(), 0xF3.toByte(), 0x97.toByte(), 0xEC.toByte(), 0x50.toByte(),
        0x07.toByte(), 0x49.toByte(), 0xB7.toByte(), 0x58.toByte(), 0xF5.toByte(), 0x53.toByte(), 0xAE.toByte(), 0x7C.toByte(),
        0xBE.toByte(), 0xE0.toByte(), 0xB4.toByte(), 0x56.toByte(), 0xDA.toByte(), 0xE9.toByte(), 0xDB.toByte(), 0xBD.toByte(),
        0x59.toByte(), 0xBD.toByte(), 0x56.toByte(), 0x20.toByte(), 0x58.toByte(), 0x26.toByte(), 0x95.toByte(), 0xA9.toByte(),
        0x17.toByte(), 0x38.toByte(), 0x6F.toByte(), 0xA8.toByte(), 0xDF.toByte(), 0x6B.toByte(), 0x64.toByte(), 0x92.toByte(),
        0x69.toByte(), 0x16.toByte(), 0x52.toByte(), 0xBF.toByte(), 0xED.toByte(), 0x5A.toByte(), 0x21.toByte(), 0xFA.toByte(),
        0xEE.toByte(), 0xBB.toByte(), 0x83.toByte(), 0x63.toByte(), 0x31.toByte(), 0x1D.toByte(), 0x8A.toByte(), 0x0C.toByte(),
        0x2C.toByte(), 0x00.toByte(), 0xD0.toByte(), 0x98.toByte(), 0x42.toByte(), 0x1D.toByte(), 0x8F.toByte(), 0x4E.toByte(),
        0x91.toByte(), 0xEB.toByte(), 0xCD.toByte(), 0x26.toByte(), 0x79.toByte(), 0xBD.toByte(), 0x99.toByte(), 0xB1.toByte(),
        0x0F.toByte(), 0xE3.toByte(), 0x91.toByte(), 0x66.toByte(), 0xAF.toByte(), 0x3E.toByte(), 0x6D.toByte(), 0xEC.toByte(),
        0x7B.toByte(), 0x63.toByte(), 0x1F.toByte(), 0x1A.toByte(), 0xA6.toByte(), 0xBC.toByte(), 0x5D.toByte(), 0x7C.toByte(),
        0x75.toByte(), 0xF6.toByte(), 0xE0.toByte(), 0x01.toByte(), 0x61.toByte(), 0x64.toByte(), 0x24.toByte(), 0x91.toByte(),
        0xA3.toByte(), 0xCF.toByte(), 0x4D.toByte(), 0x38.toByte(), 0x5B.toByte(), 0xE6.toByte(), 0x6B.toByte(), 0x2D.toByte(),
        0xC6.toByte(), 0x2F.toByte(), 0x13.toByte(), 0xD2.toByte(), 0xEC.toByte(), 0x8C.toByte(), 0x90.toByte(), 0x34.toByte(),
        0xB3.toByte(), 0x98.toByte(), 0x4A.toByte(), 0x5B.toByte(), 0x3A.toByte(), 0xB2.toByte(), 0x81.toByte(), 0x23.toByte(),
        0x0D.toByte(), 0x6E.toByte(), 0x20.toByte(), 0x48.toByte(), 0x7A.toByte(), 0x1E.toByte(), 0xB8.toByte(), 0x2A.toByte(),
        0x0C.toByte(), 0xBA.toByte(), 0xD5.toByte(), 0x82.toByte(), 0x7D.toByte(), 0x5C.toByte(), 0xB2.toByte(), 0x07.toByte(),
        0xFE.toByte(), 0xC3.toByte(), 0x5D.toByte(), 0x32.toByte(), 0x2B.toByte(), 0xB4.toByte(), 0xFF.toByte(), 0xD0.toByte(),
        0xE2.toByte(), 0x5F.toByte(), 0x3C.toByte(), 0x39.toByte(), 0x66.toByte(), 0xAA.toByte(), 0x78.toByte(), 0x8F.toByte(),
        0x2A.toByte(), 0x0B.toByte(), 0x5A.toByte(), 0x6B.toByte(), 0xF4.toByte(), 0x1A.toByte(), 0x63.toByte(), 0x6C.toByte(),
        0xB6.toByte(), 0x81.toByte(), 0x3F.toByte(), 0x4F.toByte(), 0xF1.toByte(), 0x01.toByte(), 0x76.toByte(), 0x75.toByte(),
        0xE2.toByte(), 0xAC.toByte(), 0x72.toByte(), 0xB7.toByte(), 0x81.toByte(), 0x64.toByte(), 0x4E.toByte(), 0x8C.toByte(),
        0x70.toByte(), 0x2C.toByte(), 0x71.toByte(), 0xAA.toByte(), 0x50.toByte(), 0x16.toByte(), 0xC6.toByte(), 0x3A.toByte(),
        0x2A.toByte(), 0x44.toByte(), 0x7C.toByte(), 0x86.toByte(), 0x13.toByte(), 0x4C.toByte(), 0x13.toByte(), 0x31.toByte(),
        0xA6.toByte(), 0x14.toByte(), 0x30.toByte(), 0x69.toByte(), 0x4D.toByte(), 0x0D.toByte(), 0xA3.toByte(), 0x59.toByte(),
        0x70.toByte(), 0x80.toByte(), 0xC4.toByte(), 0x2C.toByte(), 0xB2.toByte(), 0xA7.toByte(), 0xE1.toByte(), 0xE8.toByte(),
        0xE0.toByte(), 0x6A.toByte(), 0x08.toByte(), 0x81.toByte(), 0x44.toByte(), 0xE6.toByte(), 0xCF.toByte(), 0x9B.toByte(),
        0xC0.toByte(), 0x98.toByte(), 0x9B.toByte(), 0x19.toByte(), 0xA1.toByte(), 0x45.toByte(), 0x2F.toByte(), 0xC8.toByte(),
        0xCF.toByte(), 0x9D.toByte(), 0x81.toByte(), 0x29.toByte(), 0xED.toByte(), 0x23.toByte(), 0x89.toByte(), 0x96.toByte(),
        0x9E.toByte(), 0xCB.toByte(), 0xDD.toByte(), 0x67.toByte(), 0x20.toByte(), 0x92.toByte(), 0x4B.toByte(), 0x47.toByte(),
        0x14.toByte(), 0x2D.toByte(), 0x7B.toByte(), 0x35.toByte(), 0x23.toByte(), 0x7B.toByte(), 0x28.toByte(), 0xC1.toByte(),
        0xC1.toByte(), 0x02.toByte(), 0xE6.toByte(), 0xE4.toByte(), 0xC5.toByte(), 0x6C.toByte(), 0x39.toByte(), 0x05.toByte(),
        0x9B.toByte(), 0x6A.toByte(), 0x81.toByte(), 0x77.toByte(), 0xC8.toByte(), 0x34.toByte(), 0x70.toByte(), 0xB0.toByte(),
        0xB6.toByte(), 0xFC.toByte(), 0xF1.toByte(), 0x5C.toByte(), 0x10.toByte(), 0x2E.toByte(), 0x6F.toByte(), 0xE0.toByte(),
        0xA0.toByte(), 0x4B.toByte(), 0x65.toByte(), 0xAC.toByte(), 0xE3.toByte(), 0x72.toByte(), 0x09.toByte(), 0x63.toByte(),
        0x6A.toByte(), 0x11.toByte(), 0xED.toByte(), 0xF5.toByte(), 0xD7.toByte(), 0x46.toByte(), 0x9D.toByte(), 0xD2.toByte(),
        0x31.toByte(), 0x78.toByte(), 0x79.toByte(), 0xEF.toByte(), 0x3B.toByte(), 0x14.toByte(), 0xEB.toByte(), 0xB5.toByte(),
        0xF0.toByte(), 0x7D.toByte(), 0x04.toByte(), 0x93.toByte(), 0x6F.toByte(), 0xDA.toByte(), 0xAB.toByte(), 0x2C.toByte(),
        0x3E.toByte(), 0xBC.toByte(), 0xF1.toByte(), 0xE1.toByte(), 0x1A.toByte(), 0x94.toByte(), 0x08.toByte(), 0xF0.toByte(),
        0x3C.toByte(), 0x6B.toByte(), 0x93.toByte(), 0x3B.toByte(), 0xE9.toByte(), 0x48.toByte(), 0xAB.toByte(), 0x6B.toByte(),
        0x39.toByte(), 0x6F.toByte(), 0x40.toByte(), 0x99.toByte(), 0x10.toByte(), 0x1C.toByte(), 0x68.toByte(), 0x9E.toByte(),
        0x27.toByte(), 0x93.toByte(), 0xF5.toByte(), 0xCF.toByte(), 0x98.toByte(), 0xB5.toByte(), 0x90.toByte(), 0xD1.toByte(),
        0x46.toByte(), 0x4C.toByte(), 0x14.toByte(), 0x33.toByte(), 0xFD.toByte(), 0x5A.toByte(), 0xCA.toByte(), 0xD8.toByte(),
        0xED.toByte(), 0x56.toByte(), 0xEF.toByte(), 0xDB.toByte(), 0x56.toByte(), 0xED.toByte(), 0xC3.toByte(), 0xC6.toByte(),
        0x8A.toByte(), 0x6E.toByte(), 0xFF.toByte(), 0xB8.toByte(), 0x48.toByte(), 0x9F.toByte(), 0x26.toByte(), 0xA7.toByte(),
        0x22.toByte(), 0x48.toByte(), 0xF4.toByte(), 0x0C.toByte(), 0x2C.toByte(), 0x6F.toByte(), 0x58.toByte(), 0xC9.toByte(),
        0x79.toByte(), 0x5C.toByte(), 0x96.toByte(), 0x54.toByte(), 0x13.toByte(), 0x3C.toByte(), 0x01.toByte(), 0xC5.toByte(),
        0x4F.toByte(), 0x16.toByte(), 0xDB.toByte(), 0xAF.toByte(), 0x76.toByte(), 0xBC.toByte(), 0xA8.toByte(), 0x82.toByte(),
        0xC8.toByte(), 0x8E.toByte(), 0xAA.toByte(), 0x65.toByte(), 0x04.toByte(), 0xC2.toByte(), 0xA2.toByte(), 0x48.toByte(),
        0xB1.toByte(), 0x9E.toByte(), 0x01.toByte(), 0x3F.toByte(), 0x0E.toByte(), 0x2E.toByte(), 0xA4.toByte(), 0xCB.toByte(),
        0xC8.toByte(), 0xDF.toByte(), 0x2F.toByte(), 0x6D.toByte(), 0x2D.toByte(), 0x4A.toByte(), 0x73.toByte(), 0x32.toByte(),
        0x97.toByte(), 0x60.toByte(), 0x47.toByte(), 0xD8.toByte(), 0xF1.toByte(), 0x81.toByte(), 0x67.toByte(), 0x5F.toByte(),
        0xD8.toByte(), 0x17.toByte(), 0x93.toByte(), 0xC4.toByte(), 0x63.toByte(), 0xC8.toByte(), 0x24.toByte(), 0xA2.toByte(),
        0x77.toByte(), 0x7D.toByte(), 0x19.toByte(), 0x89.toByte(), 0x49.toByte(), 0xD5.toByte(), 0x8A.toByte(), 0xC6.toByte(),
        0x77.toByte(), 0xE7.toByte(), 0xF0.toByte(), 0x0D.toByte(), 0xAB.toByte(), 0x76.toByte(), 0x1F.toByte(), 0xA5.toByte(),
        0xFF.toByte(), 0x25.toByte(), 0x84.toByte(), 0xE0.toByte(), 0x76.toByte(), 0x0A.toByte(), 0x89.toByte(), 0x4F.toByte(),
        0xF0.toByte(), 0x62.toByte(), 0x7B.toByte(), 0x4C.toByte(), 0xC5.toByte(), 0xE1.toByte(), 0x0A.toByte(), 0x9C.toByte(),
        0xD3.toByte(), 0x05.toByte(), 0xA4.toByte(), 0xEA.toByte(), 0x10.toByte(), 0x66.toByte(), 0xA2.toByte(), 0xA9.toByte(),
        0xA8.toByte(), 0xBF.toByte(), 0x25.toByte(), 0xCF.toByte(), 0xD4.toByte(), 0x9C.toByte(), 0x26.toByte(), 0x7B.toByte(),
        0xAB.toByte(), 0x3D.toByte(), 0xA4.toByte(), 0xD8.toByte(), 0x00.toByte(), 0xF1.toByte(), 0xDC.toByte(), 0xE6.toByte(),
        0xCC.toByte(), 0x88.toByte(), 0x85.toByte(), 0xF7.toByte(), 0x09.toByte(), 0x0A.toByte(), 0x9C.toByte(), 0x39.toByte(),
        0x7C.toByte(), 0x65.toByte(), 0xAE.toByte(), 0xAF.toByte(), 0x92.toByte(), 0x0A.toByte(), 0x50.toByte(), 0x47.toByte(),
        0x55.toByte(), 0x48.toByte(), 0x7E.toByte(), 0xF9.toByte(), 0x46.toByte(), 0x57.toByte(), 0x76.toByte(), 0xE5.toByte(),
        0x9D.toByte(), 0x95.toByte(), 0x32.toByte(), 0xF2.toByte(), 0xA8.toByte(), 0xCA.toByte(), 0x70.toByte(), 0x13.toByte(),
        0xE2.toByte(), 0xC0.toByte(), 0x10.toByte(), 0x02.toByte(), 0xA8.toByte(), 0xE0.toByte(), 0x43.toByte(), 0xED.toByte(),
        0xF3.toByte(), 0xD8.toByte(), 0xEF.toByte(), 0x74.toByte(), 0x2F.toByte(), 0x78.toByte(), 0x15.toByte(), 0x61.toByte(),
        0xE0.toByte(), 0x82.toByte(), 0x22.toByte(), 0x12.toByte(), 0x63.toByte(), 0xCA.toByte(), 0x8C.toByte(), 0x90.toByte(),
        0x43.toByte(), 0x79.toByte(), 0xE7.toByte(), 0x7F.toByte(), 0x00.toByte(), 0xAE.toByte(), 0x0C.toByte(), 0xB6.toByte(),
        0xAB.toByte(), 0x77.toByte(), 0x6F.toByte(), 0xA9.toByte(), 0x01.toByte(), 0x44.toByte(), 0xC4.toByte(), 0xB2.toByte(),
        0xDA.toByte(), 0x3C.toByte(), 0x50.toByte(), 0xF5.toByte(), 0xED.toByte(), 0x3E.toByte(), 0x8E.toByte(), 0xFC.toByte(),
        0x55.toByte(), 0x26.toByte(), 0xC8.toByte(), 0xB6.toByte(), 0xED.toByte(), 0x7C.toByte(), 0x7C.toByte(), 0x67.toByte(),
        0x66.toByte(), 0x78.toByte(), 0xE1.toByte(), 0x2E.toByte(), 0xFA.toByte(), 0xC8.toByte(), 0x6E.toByte(), 0xCF.toByte(),
        0x12.toByte(), 0xFF.toByte(), 0x2C.toByte(), 0x49.toByte(), 0x40.toByte(), 0xFD.toByte(), 0xF0.toByte(), 0xF3.toByte(),
        0x4E.toByte(), 0x77.toByte(), 0x0F.toByte(), 0x8A.toByte(), 0x95.toByte(), 0x26.toByte(), 0xF1.toByte(), 0xFC.toByte(),
        0xEE.toByte(), 0xA8.toByte(), 0xBE.toByte(), 0xB6.toByte(), 0x6C.toByte(), 0x54.toByte(), 0x19.toByte(), 0x88.toByte(),
        0xD4.toByte(), 0x2E.toByte(), 0xE1.toByte(), 0x10.toByte(), 0xD5.toByte(), 0xED.toByte(), 0x49.toByte(), 0x0F.toByte(),
        0x7D.toByte(), 0xB8.toByte(), 0xAA.toByte(), 0xFB.toByte(), 0xA6.toByte(), 0x97.toByte(), 0x09.toByte(), 0x7A.toByte(),
        0xA8.toByte(), 0xCC.toByte(), 0xDA.toByte(), 0x3D.toByte(), 0x6A.toByte(), 0x24.toByte(), 0x8D.toByte(), 0x5D.toByte(),
        0x4E.toByte(), 0xD7.toByte(), 0x2A.toByte(), 0x9E.toByte(), 0xD5.toByte(), 0xDD.toByte(), 0x48.toByte(), 0x12.toByte(),
        0xAE.toByte(), 0x6F.toByte(), 0xF6.toByte(), 0x36.toByte(), 0x8E.toByte(), 0x1C.toByte(), 0xDA.toByte(), 0xC1.toByte(),
        0x34.toByte(), 0xDD.toByte(), 0xB1.toByte(), 0x11.toByte(), 0xE0.toByte(), 0x6D.toByte(), 0xD5.toByte(), 0xD5.toByte(),
        0x62.toByte(), 0xDE.toByte(), 0x6A.toByte(), 0x43.toByte(), 0xC5.toByte(), 0xE6.toByte(), 0xAB.toByte(), 0xB7.toByte(),
        0x7C.toByte(), 0x1E.toByte(), 0x94.toByte(), 0x9C.toByte(), 0x43.toByte(), 0xF3.toByte(), 0x7C.toByte(), 0xED.toByte(),
        0x97.toByte(), 0x6C.toByte(), 0x01.toByte(), 0x75.toByte(), 0xBF.toByte(), 0xB1.toByte(), 0x90.toByte(), 0xCA.toByte(),
        0x9E.toByte(), 0xEC.toByte(), 0x7E.toByte(), 0x22.toByte(), 0x52.toByte(), 0x7E.toByte(), 0x8E.toByte(), 0xB6.toByte(),
        0x62.toByte(), 0xA3.toByte(), 0xD6.toByte(), 0x66.toByte(), 0xA2.toByte(), 0x2B.toByte(), 0xE0.toByte(), 0x28.toByte(),
        0x9F.toByte(), 0x05.toByte(), 0x9D.toByte(), 0x39.toByte(), 0x84.toByte(), 0xF7.toByte(), 0x0D.toByte(), 0xDF.toByte(),
        0x7D.toByte(), 0x2E.toByte(), 0x3C.toByte(), 0xDB.toByte(), 0x44.toByte(), 0xFD.toByte(), 0x47.toByte(), 0x38.toByte(),
        0xF1.toByte(), 0x00.toByte(), 0x90.toByte(), 0x95.toByte(), 0x4A.toByte(), 0x57.toByte(), 0xED.toByte(), 0xA9.toByte(),
        0xB4.toByte(), 0x2E.toByte(), 0xF7.toByte(), 0x2B.toByte(), 0xD6.toByte(), 0xFF.toByte(), 0xE4.toByte(), 0xFA.toByte(),
        0x11.toByte(), 0x6F.toByte(), 0xC9.toByte(), 0x2D.toByte(), 0x9B.toByte(), 0x5B.toByte(), 0xB5.toByte(), 0xB1.toByte(),
        0x6E.toByte(), 0xF4.toByte(), 0x2B.toByte(), 0x3D.toByte(), 0xCF.toByte(), 0x68.toByte(), 0x87.toByte(), 0xE8.toByte(),
        0xFE.toByte(), 0x78.toByte(), 0x06.toByte(), 0x24.toByte(), 0x9E.toByte(), 0x7C.toByte(), 0x0D.toByte(), 0xBD.toByte(),
        0xD1.toByte(), 0xFD.toByte(), 0xBB.toByte(), 0xFF.toByte(), 0xA2.toByte(), 0xB9.toByte(), 0x71.toByte(), 0xC2.toByte(),
        0x65.toByte(), 0x59.toByte(), 0x20.toByte(), 0x11.toByte(), 0x5D.toByte(), 0x96.toByte(), 0xF4.toByte(), 0xC9.toByte(),
        0x7C.toByte(), 0xC5.toByte(), 0xB8.toByte(), 0xA0.toByte(), 0x9F.toByte(), 0x85.toByte(), 0x3A.toByte(), 0x19.toByte(),
        0x3A.toByte(), 0xEB.toByte(), 0xBB.toByte(), 0x44.toByte(), 0x61.toByte(), 0x9B.toByte(), 0xA0.toByte(), 0xB8.toByte(),
        0xAB.toByte(), 0x55.toByte(), 0xFA.toByte(), 0xA7.toByte(), 0x7E.toByte(), 0xBE.toByte(), 0xD1.toByte(), 0x2D.toByte(),
        0xEC.toByte(), 0x26.toByte(), 0x34.toByte(), 0x93.toByte(), 0x4B.toByte(), 0x29.toByte(), 0xDE.toByte(), 0xDA.toByte(),
        0x90.toByte(), 0xD1.toByte(), 0x8F.toByte(), 0x28.toByte(), 0x91.toByte(), 0xE3.toByte(), 0x2D.toByte(), 0x46.toByte(),
        0x7D.toByte(), 0xF1.toByte(), 0x77.toByte(), 0x5C.toByte(), 0xF0.toByte(), 0xDB.toByte(), 0xBD.toByte(), 0xBB.toByte(),
        0x1D.toByte(), 0xB9.toByte(), 0xD3.toByte(), 0x59.toByte(), 0xE8.toByte(), 0x01.toByte(), 0x3B.toByte(), 0x88.toByte(),
        0x31.toByte(), 0x81.toByte(), 0x31.toByte(), 0x94.toByte(), 0xCD.toByte(), 0xFE.toByte(), 0x5D.toByte(), 0x94.toByte(),
        0x81.toByte(), 0xA4.toByte(), 0xE4.toByte(), 0xCB.toByte(), 0x21.toByte(), 0x82.toByte(), 0x4E.toByte(), 0xD7.toByte(),
        0xCC.toByte(), 0xA2.toByte(), 0xE8.toByte(), 0x22.toByte(), 0xB5.toByte(), 0xD3.toByte(), 0x4E.toByte(), 0x83.toByte(),
        0xA9.toByte(), 0x8E.toByte(), 0x47.toByte(), 0x56.toByte(), 0xE3.toByte(), 0x45.toByte(), 0x76.toByte(), 0x0B.toByte(),
        0x13.toByte(), 0x4F.toByte(), 0xB1.toByte(), 0x4E.toByte(), 0xC5.toByte(), 0x19.toByte(), 0x44.toByte(), 0x3A.toByte(),
        0xF5.toByte(), 0xA3.toByte(), 0x75.toByte(), 0xFB.toByte(), 0x55.toByte(), 0x08.toByte(), 0x84.toByte(), 0xEF.toByte(),
        0x91.toByte(), 0x7A.toByte(), 0x88.toByte(), 0x4B.toByte(), 0xA0.toByte(), 0x49.toByte(), 0x71.toByte(), 0x86.toByte(),
        0x2A.toByte(), 0xC1.toByte(), 0x57.toByte(), 0xC6.toByte(), 0x5C.toByte(), 0xB3.toByte(), 0x95.toByte(), 0xC8.toByte(),
        0x5B.toByte(), 0xBD.toByte(), 0x60.toByte(), 0xD4.toByte(), 0x56.toByte(), 0x07.toByte(), 0x3E.toByte(), 0x63.toByte(),
        0x1E.toByte(), 0x02.toByte(), 0xAF.toByte(), 0x71.toByte(), 0x4C.toByte(), 0x90.toByte(), 0xC2.toByte(), 0x88.toByte(),
        0x2F.toByte(), 0xF3.toByte(), 0xDF.toByte(), 0x94.toByte(), 0xEB.toByte(), 0xBF.toByte(), 0x7F.toByte(), 0x0B.toByte(),
        0x96.toByte(), 0x23.toByte(), 0x49.toByte(), 0x25.toByte(), 0x53.toByte(), 0xCE.toByte(), 0x94.toByte(), 0xB1.toByte(),
        0x1A.toByte(), 0x5F.toByte(), 0x50.toByte(), 0xAA.toByte(), 0xA8.toByte(), 0x48.toByte(), 0x7A.toByte(), 0x61.toByte(),
        0xD0.toByte(), 0x7A.toByte(), 0x5A.toByte(), 0xC3.toByte(), 0xBE.toByte(), 0xBF.toByte(), 0x62.toByte(), 0xF1.toByte(),
        0xFD.toByte(), 0xBC.toByte(), 0x60.toByte(), 0x82.toByte(), 0xC1.toByte(), 0x3B.toByte(), 0x8B.toByte(), 0x77.toByte(),
        0x52.toByte(), 0x91.toByte(), 0xC3.toByte(), 0x93.toByte(), 0xB7.toByte(), 0x4C.toByte(), 0x26.toByte(), 0x87.toByte(),
        0x25.toByte(), 0x56.toByte(), 0x93.toByte(), 0xA2.toByte(), 0xC0.toByte(), 0xFD.toByte(), 0x0A.toByte(), 0xD8.toByte(),
        0x59.toByte(), 0xA0.toByte(), 0xE1.toByte(), 0xA8.toByte(), 0x61.toByte(), 0x63.toByte(), 0x3D.toByte(), 0xDC.toByte(),
        0x77.toByte(), 0x00.toByte(), 0x1E.toByte(), 0xD9.toByte(), 0x24.toByte(), 0x8B.toByte(), 0x1F.toByte(), 0x14.toByte(),
        0x6E.toByte(), 0x27.toByte(), 0xBF.toByte(), 0x8B.toByte(), 0xB1.toByte(), 0x58.toByte(), 0xC4.toByte(), 0x6A.toByte(),
        0x4F.toByte(), 0x33.toByte(), 0xF2.toByte(), 0x55.toByte(), 0x8B.toByte(), 0x07.toByte(), 0xD2.toByte(), 0x38.toByte(),
        0xEC.toByte(), 0xDB.toByte(), 0xB5.toByte(), 0x4A.toByte(), 0x12.toByte(), 0x67.toByte(), 0xC8.toByte(), 0xAC.toByte(),
        0xD5.toByte(), 0xEF.toByte(), 0xB5.toByte(), 0xDD.toByte(), 0xF3.toByte(), 0x13.toByte(), 0xE4.toByte(), 0xFC.toByte(),
        0x4B.toByte(), 0x13.toByte(), 0x4A.toByte(), 0xC9.toByte(), 0xD3.toByte(), 0x13.toByte(), 0xD9.toByte(), 0x20.toByte(),
        0x22.toByte(), 0x36.toByte(), 0x71.toByte(), 0x90.toByte(), 0xC7.toByte(), 0xCD.toByte(), 0x0E.toByte(), 0x32.toByte(),
        0x52.toByte(), 0x73.toByte(), 0xFE.toByte(), 0xFE.toByte(), 0x4B.toByte(), 0x5D.toByte(), 0x82.toByte(), 0xB2.toByte(),
        0x7E.toByte(), 0x1D.toByte(), 0xC7.toByte(), 0xB6.toByte(), 0xCA.toByte(), 0x08.toByte(), 0x66.toByte(), 0x47.toByte(),
        0x9A.toByte(), 0xBA.toByte(), 0x24.toByte(), 0xC0.toByte(), 0x71.toByte(), 0x88.toByte(), 0x1E.toByte(), 0x90.toByte(),
        0x17.toByte()
    )

    private val privMask = byteArrayOf(
        0x34.toByte(), 0x7C.toByte(), 0xA9.toByte(), 0x49.toByte(), 0x44.toByte(), 0x4C.toByte(), 0x2C.toByte(), 0x6F.toByte(),
        0xF4.toByte(), 0x8F.toByte(), 0x95.toByte(), 0xB3.toByte(), 0xCA.toByte(), 0x6B.toByte(), 0x19.toByte(), 0x54.toByte(),
        0xB6.toByte(), 0x87.toByte(), 0xEC.toByte(), 0xF4.toByte(), 0xC7.toByte(), 0x25.toByte(), 0x7D.toByte(), 0x0C.toByte(),
        0x28.toByte(), 0x38.toByte(), 0xAE.toByte(), 0xC2.toByte(), 0x3B.toByte(), 0xCD.toByte(), 0x70.toByte(), 0xB5.toByte(),
        0x23.toByte(), 0xBF.toByte(), 0x18.toByte(), 0x58.toByte(), 0xF4.toByte(), 0x8B.toByte(), 0x7E.toByte(), 0x44.toByte(),
        0x20.toByte(), 0xBA.toByte(), 0x40.toByte(), 0x78.toByte(), 0x47.toByte(), 0x93.toByte(), 0x21.toByte(), 0x35.toByte(),
        0x50.toByte(), 0x09.toByte(), 0xC3.toByte(), 0x37.toByte(), 0x48.toByte(), 0xF9.toByte(), 0x93.toByte(), 0xB1.toByte(),
        0xD2.toByte(), 0xB2.toByte(), 0x78.toByte(), 0x12.toByte(), 0x94.toByte(), 0xBB.toByte(), 0xAA.toByte(), 0xD1.toByte(),
        0xA5.toByte(), 0xED.toByte(), 0x18.toByte(), 0x5C.toByte(), 0x67.toByte(), 0x52.toByte(), 0x31.toByte(), 0x4A.toByte(),
        0xD2.toByte(), 0x9B.toByte(), 0xB1.toByte(), 0x13.toByte(), 0xB6.toByte(), 0x54.toByte(), 0xF3.toByte(), 0x57.toByte(),
        0xB1.toByte(), 0xCA.toByte(), 0x94.toByte(), 0x67.toByte(), 0x7A.toByte(), 0xF5.toByte(), 0x6D.toByte(), 0xE9.toByte(),
        0xF1.toByte(), 0x31.toByte(), 0xF0.toByte(), 0xCF.toByte(), 0xF5.toByte(), 0x03.toByte(), 0xAA.toByte(), 0x93.toByte(),
        0x66.toByte(), 0xEF.toByte(), 0x34.toByte(), 0xA0.toByte(), 0xE8.toByte(), 0x85.toByte(), 0x1F.toByte(), 0x80.toByte(),
        0x67.toByte(), 0xE4.toByte(), 0x2A.toByte(), 0xB0.toByte(), 0xB7.toByte(), 0xDC.toByte(), 0x69.toByte(), 0x66.toByte(),
        0xC0.toByte(), 0x58.toByte(), 0x79.toByte(), 0xBC.toByte(), 0xBC.toByte(), 0x6D.toByte(), 0x99.toByte(), 0x8D.toByte(),
        0x95.toByte(), 0x0D.toByte(), 0x41.toByte(), 0x95.toByte(), 0x9D.toByte(), 0x08.toByte(), 0xF0.toByte(), 0xC2.toByte(),
        0xE0.toByte(), 0xD3.toByte(), 0x9C.toByte(), 0x04.toByte(), 0xE1.toByte(), 0x43.toByte(), 0x0C.toByte(), 0x85.toByte(),
        0x5F.toByte(), 0x2C.toByte(), 0xB0.toByte(), 0x60.toByte(), 0x82.toByte(), 0x3F.toByte(), 0x9B.toByte(), 0x49.toByte(),
        0xB9.toByte(), 0xE7.toByte(), 0x23.toByte(), 0xAA.toByte(), 0xE7.toByte(), 0xB8.toByte(), 0x9E.toByte(), 0x27.toByte(),
        0xB8.toByte(), 0xB6.toByte(), 0x3D.toByte(), 0xFA.toByte(), 0x35.toByte(), 0xC1.toByte(), 0x82.toByte(), 0x23.toByte(),
        0x5B.toByte(), 0xD1.toByte(), 0xC5.toByte(), 0xDF.toByte(), 0x85.toByte(), 0x6D.toByte(), 0x7E.toByte(), 0xB8.toByte(),
        0x3C.toByte(), 0x48.toByte(), 0x73.toByte(), 0x9D.toByte(), 0x01.toByte(), 0x92.toByte(), 0xBF.toByte(), 0x1E.toByte(),
        0x43.toByte(), 0xD1.toByte(), 0xEB.toByte(), 0x28.toByte(), 0xEA.toByte(), 0xEB.toByte(), 0xC3.toByte(), 0xFF.toByte(),
        0x80.toByte(), 0x42.toByte(), 0xE7.toByte(), 0x18.toByte(), 0xFD.toByte(), 0x54.toByte(), 0x6A.toByte(), 0xE4.toByte(),
        0x9D.toByte(), 0xC2.toByte(), 0x3B.toByte(), 0x53.toByte(), 0x5A.toByte(), 0xA0.toByte(), 0x8B.toByte(), 0x97.toByte(),
        0x0D.toByte(), 0x2E.toByte(), 0x4C.toByte(), 0x0F.toByte(), 0x57.toByte(), 0x63.toByte(), 0xF2.toByte(), 0xB4.toByte(),
        0x1B.toByte(), 0xE4.toByte(), 0x96.toByte(), 0xAB.toByte(), 0xA8.toByte(), 0x3D.toByte(), 0x51.toByte(), 0x30.toByte(),
        0x38.toByte(), 0x99.toByte(), 0x75.toByte(), 0x66.toByte(), 0x08.toByte(), 0xE7.toByte(), 0xAF.toByte(), 0xDE.toByte(),
        0xE7.toByte(), 0x43.toByte(), 0x45.toByte(), 0x50.toByte(), 0xAE.toByte(), 0x8C.toByte(), 0x98.toByte(), 0x75.toByte(),
        0x29.toByte(), 0x30.toByte(), 0x9A.toByte(), 0x74.toByte(), 0x9B.toByte(), 0xD3.toByte(), 0xF5.toByte(), 0x31.toByte(),
        0x34.toByte(), 0x9F.toByte(), 0xD8.toByte(), 0xF0.toByte(), 0x5A.toByte(), 0xD4.toByte(), 0x25.toByte(), 0xBC.toByte(),
        0x93.toByte(), 0x23.toByte(), 0x4C.toByte(), 0xE7.toByte(), 0x64.toByte(), 0x13.toByte(), 0x3F.toByte(), 0x71.toByte(),
        0xCC.toByte(), 0xCB.toByte(), 0x6D.toByte(), 0x26.toByte(), 0x9E.toByte(), 0x6B.toByte(), 0xCC.toByte(), 0x1E.toByte(),
        0xD8.toByte(), 0x53.toByte(), 0x96.toByte(), 0x26.toByte(), 0x0E.toByte(), 0x6F.toByte(), 0x45.toByte(), 0x7A.toByte(),
        0x0B.toByte(), 0x4D.toByte(), 0x73.toByte(), 0x0E.toByte(), 0xCD.toByte(), 0x50.toByte(), 0x59.toByte(), 0xB9.toByte(),
        0x96.toByte(), 0xA7.toByte(), 0xE5.toByte(), 0xAE.toByte(), 0xD1.toByte(), 0xFC.toByte(), 0x69.toByte(), 0x03.toByte(),
        0x16.toByte(), 0x70.toByte(), 0x69.toByte(), 0xE8.toByte(), 0xF0.toByte(), 0x87.toByte(), 0x83.toByte(), 0x20.toByte(),
        0x0C.toByte(), 0x6E.toByte(), 0x21.toByte(), 0x4A.toByte(), 0xF8.toByte(), 0x1F.toByte(), 0xB8.toByte(), 0x7A.toByte(),
        0xDD.toByte(), 0x75.toByte(), 0x9A.toByte(), 0xC2.toByte(), 0x83.toByte(), 0xA5.toByte(), 0x21.toByte(), 0x8C.toByte(),
        0xB3.toByte(), 0xBE.toByte(), 0xC4.toByte(), 0x63.toByte(), 0xE0.toByte(), 0x68.toByte(), 0xDC.toByte(), 0x2C.toByte(),
        0xF4.toByte(), 0x27.toByte(), 0x0D.toByte(), 0x9C.toByte(), 0x89.toByte(), 0x11.toByte(), 0xAD.toByte(), 0x1D.toByte(),
        0xB3.toByte(), 0x6A.toByte(), 0x4C.toByte(), 0xE4.toByte(), 0xF0.toByte(), 0xD4.toByte(), 0xB9.toByte(), 0xA2.toByte(),
        0x43.toByte(), 0xD0.toByte(), 0x60.toByte(), 0x01.toByte(), 0x9D.toByte(), 0x53.toByte(), 0x65.toByte(), 0x98.toByte(),
        0xE8.toByte(), 0x2D.toByte(), 0x10.toByte(), 0x2B.toByte(), 0xD7.toByte(), 0x35.toByte(), 0xD2.toByte(), 0xA3.toByte(),
        0x3D.toByte(), 0xEE.toByte(), 0xFA.toByte(), 0x1C.toByte(), 0x92.toByte(), 0x54.toByte(), 0xF4.toByte(), 0xB8.toByte(),
        0x52.toByte(), 0x6A.toByte(), 0x06.toByte(), 0x93.toByte(), 0xDA.toByte(), 0x7D.toByte(), 0x25.toByte(), 0x55.toByte(),
        0x1E.toByte(), 0x54.toByte(), 0x79.toByte(), 0x0E.toByte(), 0xBD.toByte(), 0xB5.toByte(), 0x2B.toByte(), 0x4C.toByte(),
        0xAD.toByte(), 0x75.toByte(), 0x06.toByte(), 0xB3.toByte(), 0xF7.toByte(), 0x0D.toByte(), 0x5A.toByte(), 0x40.toByte(),
        0x63.toByte(), 0x22.toByte(), 0x9D.toByte(), 0xE7.toByte(), 0xF2.toByte(), 0x1C.toByte(), 0x89.toByte(), 0xA6.toByte(),
        0x07.toByte(), 0x7E.toByte(), 0xC9.toByte(), 0x42.toByte(), 0x4D.toByte(), 0x87.toByte(), 0x59.toByte(), 0xC2.toByte(),
        0x30.toByte(), 0xD0.toByte(), 0xF2.toByte(), 0xDA.toByte(), 0xF3.toByte(), 0x83.toByte(), 0x1A.toByte(), 0x98.toByte(),
        0x63.toByte(), 0xCA.toByte(), 0x9B.toByte(), 0xE6.toByte(), 0x3A.toByte(), 0x96.toByte(), 0x67.toByte(), 0x19.toByte(),
        0xF0.toByte(), 0x7F.toByte(), 0xB7.toByte(), 0xF4.toByte(), 0x38.toByte(), 0xDF.toByte(), 0x50.toByte(), 0x20.toByte(),
        0x13.toByte(), 0xC3.toByte(), 0x4B.toByte(), 0x5F.toByte(), 0x71.toByte(), 0xC5.toByte(), 0x52.toByte(), 0xE9.toByte(),
        0x66.toByte(), 0x43.toByte(), 0x7A.toByte(), 0xBA.toByte(), 0x18.toByte(), 0x3C.toByte(), 0xF7.toByte(), 0x93.toByte(),
        0xAE.toByte(), 0xA4.toByte(), 0xAA.toByte(), 0x12.toByte(), 0xBC.toByte(), 0x8D.toByte(), 0x2B.toByte(), 0xB7.toByte(),
        0x39.toByte(), 0xA0.toByte(), 0x3E.toByte(), 0xFE.toByte(), 0xFB.toByte(), 0x59.toByte(), 0xEF.toByte(), 0xF0.toByte(),
        0xEB.toByte(), 0xA1.toByte(), 0xAB.toByte(), 0xEB.toByte(), 0xB9.toByte(), 0xE7.toByte(), 0xEF.toByte(), 0x03.toByte(),
        0xE5.toByte(), 0x90.toByte(), 0x2B.toByte(), 0x74.toByte(), 0x9F.toByte(), 0xD6.toByte(), 0x4C.toByte(), 0x06.toByte(),
        0xF4.toByte(), 0x64.toByte(), 0x8D.toByte(), 0xDA.toByte(), 0x7A.toByte(), 0xD2.toByte(), 0x5D.toByte(), 0x47.toByte(),
        0x53.toByte(), 0x67.toByte(), 0x7A.toByte(), 0x33.toByte(), 0xFE.toByte(), 0xA1.toByte(), 0x05.toByte(), 0x38.toByte(),
        0x14.toByte(), 0x10.toByte(), 0x5B.toByte(), 0x0A.toByte(), 0xBB.toByte(), 0x9D.toByte(), 0xFE.toByte(), 0x89.toByte(),
        0x81.toByte(), 0xB0.toByte(), 0x29.toByte(), 0x50.toByte(), 0x88.toByte(), 0xC7.toByte(), 0xE9.toByte(), 0x08.toByte(),
        0xB7.toByte(), 0x01.toByte(), 0x61.toByte(), 0x5D.toByte(), 0xD5.toByte(), 0xEE.toByte(), 0xB3.toByte(), 0x36.toByte(),
        0x5C.toByte(), 0x9A.toByte(), 0x8A.toByte(), 0xE1.toByte(), 0xC4.toByte(), 0x71.toByte(), 0x3A.toByte(), 0xAD.toByte(),
        0xF2.toByte(), 0xF2.toByte(), 0x35.toByte(), 0xB0.toByte(), 0xB4.toByte(), 0x94.toByte(), 0xF2.toByte(), 0x12.toByte(),
        0xCA.toByte(), 0xF1.toByte(), 0xD8.toByte(), 0x0C.toByte(), 0x86.toByte(), 0x4C.toByte(), 0xC2.toByte(), 0x98.toByte(),
        0x80.toByte(), 0x26.toByte(), 0x9C.toByte(), 0x64.toByte(), 0x5F.toByte(), 0x09.toByte(), 0x8C.toByte(), 0x79.toByte(),
        0x06.toByte(), 0x5A.toByte(), 0x36.toByte(), 0x77.toByte(), 0x53.toByte(), 0x31.toByte(), 0xB8.toByte(), 0xF2.toByte(),
        0x1D.toByte(), 0x0B.toByte(), 0xFA.toByte(), 0x74.toByte(), 0x2B.toByte(), 0x67.toByte(), 0xED.toByte(), 0x80.toByte(),
        0x49.toByte(), 0x0F.toByte(), 0xAA.toByte(), 0xA5.toByte(), 0xCD.toByte(), 0x6F.toByte(), 0x83.toByte(), 0x7A.toByte(),
        0xE6.toByte(), 0xAB.toByte(), 0xC1.toByte(), 0xEB.toByte(), 0x36.toByte(), 0x0B.toByte(), 0x01.toByte(), 0x72.toByte(),
        0xF8.toByte(), 0xD6.toByte(), 0xFA.toByte(), 0x37.toByte(), 0xCA.toByte(), 0xA1.toByte(), 0x13.toByte(), 0x0E.toByte(),
        0x32.toByte(), 0xC4.toByte(), 0xB8.toByte(), 0x1F.toByte(), 0x76.toByte(), 0x65.toByte(), 0xA1.toByte(), 0x6B.toByte(),
        0x6E.toByte(), 0xBD.toByte(), 0x36.toByte(), 0xE1.toByte(), 0x80.toByte(), 0x7A.toByte(), 0x2F.toByte(), 0x33.toByte(),
        0x8F.toByte(), 0x2C.toByte(), 0xC7.toByte(), 0xEF.toByte(), 0xAE.toByte(), 0x38.toByte(), 0x13.toByte(), 0x0C.toByte(),
        0x43.toByte(), 0x02.toByte(), 0x9B.toByte(), 0x14.toByte(), 0xF8.toByte(), 0x14.toByte(), 0x77.toByte(), 0xDD.toByte(),
        0xC9.toByte(), 0x75.toByte(), 0x02.toByte(), 0x37.toByte(), 0x95.toByte(), 0x2F.toByte(), 0xA5.toByte(), 0xA6.toByte(),
        0x96.toByte(), 0x3B.toByte(), 0x2B.toByte(), 0x0A.toByte(), 0xFC.toByte(), 0x48.toByte(), 0x26.toByte(), 0xD3.toByte(),
        0x99.toByte(), 0x10.toByte(), 0x59.toByte(), 0xBC.toByte(), 0x5F.toByte(), 0x5F.toByte(), 0x9C.toByte(), 0x4B.toByte(),
        0x64.toByte(), 0x91.toByte(), 0xF3.toByte(), 0xB4.toByte(), 0xD4.toByte(), 0x5C.toByte(), 0x65.toByte(), 0x86.toByte(),
        0x2A.toByte(), 0x60.toByte(), 0xD1.toByte(), 0x7E.toByte(), 0x04.toByte(), 0xF8.toByte(), 0x69.toByte(), 0x89.toByte(),
        0x6C.toByte(), 0x46.toByte(), 0xA1.toByte(), 0x75.toByte(), 0xD7.toByte(), 0x6E.toByte(), 0xA3.toByte(), 0xAD.toByte(),
        0x75.toByte(), 0xA1.toByte(), 0xE4.toByte(), 0x4D.toByte(), 0x0C.toByte(), 0xB2.toByte(), 0x55.toByte(), 0xC6.toByte(),
        0xFB.toByte(), 0xC9.toByte(), 0x05.toByte(), 0xF1.toByte(), 0xEA.toByte(), 0xBF.toByte(), 0x06.toByte(), 0x83.toByte(),
        0x1B.toByte(), 0x99.toByte(), 0xF4.toByte(), 0xD5.toByte(), 0x8A.toByte(), 0x87.toByte(), 0xB6.toByte(), 0xFF.toByte(),
        0xA3.toByte(), 0x78.toByte(), 0x67.toByte(), 0x00.toByte(), 0x29.toByte(), 0x61.toByte(), 0x43.toByte(), 0x17.toByte(),
        0x5A.toByte(), 0x3B.toByte(), 0x71.toByte(), 0x8A.toByte(), 0xD8.toByte(), 0xE0.toByte(), 0x56.toByte(), 0xDD.toByte(),
        0xE2.toByte(), 0x05.toByte(), 0x67.toByte(), 0xC4.toByte(), 0xC2.toByte(), 0xBA.toByte(), 0x64.toByte(), 0x77.toByte(),
        0x9E.toByte(), 0x54.toByte(), 0xD9.toByte(), 0x5A.toByte(), 0x39.toByte(), 0x18.toByte(), 0x73.toByte(), 0xAC.toByte(),
        0xF0.toByte(), 0x12.toByte(), 0xF0.toByte(), 0xB3.toByte(), 0x9A.toByte(), 0xAD.toByte(), 0xB9.toByte(), 0xCE.toByte(),
        0x17.toByte(), 0x05.toByte(), 0xFD.toByte(), 0xFF.toByte(), 0xCB.toByte(), 0x0A.toByte(), 0x0F.toByte(), 0x2A.toByte(),
        0x4A.toByte(), 0x1B.toByte(), 0xDD.toByte(), 0x33.toByte(), 0x28.toByte(), 0x40.toByte(), 0x0D.toByte(), 0xC9.toByte(),
        0x5C.toByte(), 0xD3.toByte(), 0x5B.toByte(), 0xD4.toByte(), 0xBF.toByte(), 0xE8.toByte(), 0x35.toByte(), 0x74.toByte(),
        0xC1.toByte(), 0xA4.toByte(), 0x33.toByte(), 0xE0.toByte(), 0x3F.toByte(), 0x27.toByte(), 0x49.toByte(), 0x8F.toByte(),
        0x58.toByte(), 0x90.toByte(), 0x62.toByte(), 0x0B.toByte(), 0x29.toByte(), 0xDF.toByte(), 0x14.toByte(), 0x29.toByte(),
        0xA9.toByte(), 0xAA.toByte(), 0x4E.toByte(), 0x94.toByte(), 0x1D.toByte(), 0xC7.toByte(), 0xC3.toByte(), 0xE4.toByte(),
        0x35.toByte(), 0xC3.toByte(), 0x6E.toByte(), 0xBB.toByte(), 0x1B.toByte(), 0xDC.toByte(), 0x76.toByte(), 0xD5.toByte(),
        0x20.toByte(), 0xB7.toByte(), 0x58.toByte(), 0xE9.toByte(), 0x03.toByte(), 0x2B.toByte(), 0x2B.toByte(), 0x26.toByte(),
        0xCE.toByte(), 0x61.toByte(), 0x99.toByte(), 0x19.toByte(), 0x66.toByte(), 0x0D.toByte(), 0xDA.toByte(), 0x2B.toByte(),
        0x5C.toByte(), 0xD5.toByte(), 0x46.toByte(), 0x61.toByte(), 0x08.toByte(), 0x42.toByte(), 0xE8.toByte(), 0x7E.toByte(),
        0x2A.toByte(), 0xC9.toByte(), 0x4A.toByte(), 0xF6.toByte(), 0x15.toByte(), 0x71.toByte(), 0x75.toByte(), 0xC5.toByte(),
        0x55.toByte(), 0xDF.toByte(), 0x42.toByte(), 0xB9.toByte(), 0x81.toByte(), 0x04.toByte(), 0x66.toByte(), 0xD7.toByte(),
        0xE3.toByte(), 0x5E.toByte(), 0x7A.toByte(), 0x05.toByte(), 0x73.toByte(), 0x7A.toByte(), 0x84.toByte(), 0x57.toByte(),
        0xAB.toByte(), 0x1D.toByte(), 0x65.toByte(), 0x3A.toByte(), 0x8C.toByte(), 0x2D.toByte(), 0xA2.toByte(), 0x19.toByte(),
        0x33.toByte(), 0x23.toByte(), 0xE2.toByte(), 0x88.toByte(), 0x5D.toByte(), 0x3D.toByte(), 0xCC.toByte(), 0xB8.toByte(),
        0xF5.toByte(), 0x40.toByte(), 0xBE.toByte(), 0xAC.toByte(), 0x91.toByte(), 0xF2.toByte(), 0x42.toByte(), 0xE2.toByte(),
        0xE1.toByte(), 0x12.toByte(), 0x79.toByte(), 0xD4.toByte(), 0x98.toByte(), 0xA7.toByte(), 0x09.toByte(), 0xAC.toByte(),
        0x65.toByte(), 0x79.toByte(), 0xE4.toByte(), 0x60.toByte(), 0x2D.toByte(), 0x97.toByte(), 0xA6.toByte(), 0x59.toByte(),
        0xD0.toByte(), 0x95.toByte(), 0xF2.toByte(), 0xDD.toByte(), 0xD5.toByte(), 0xD2.toByte(), 0x1D.toByte(), 0x86.toByte(),
        0x22.toByte(), 0x2B.toByte(), 0x0F.toByte(), 0xA9.toByte(), 0x23.toByte(), 0x49.toByte(), 0xFF.toByte(), 0x3B.toByte(),
        0xC2.toByte(), 0xAB.toByte(), 0x12.toByte(), 0x5C.toByte(), 0x30.toByte(), 0x3A.toByte(), 0x9F.toByte(), 0x12.toByte(),
        0x29.toByte(), 0x3A.toByte(), 0xC5.toByte(), 0x30.toByte(), 0xF9.toByte(), 0x71.toByte(), 0x57.toByte(), 0xB1.toByte(),
        0x9B.toByte(), 0xFB.toByte(), 0x77.toByte(), 0xAC.toByte(), 0xED.toByte(), 0xC2.toByte(), 0xDD.toByte(), 0x3B.toByte(),
        0x44.toByte(), 0x55.toByte(), 0x3B.toByte(), 0xB3.toByte(), 0x79.toByte(), 0xD1.toByte(), 0xE3.toByte(), 0x02.toByte(),
        0x66.toByte(), 0x3A.toByte(), 0x08.toByte(), 0xA7.toByte(), 0x6F.toByte(), 0xFA.toByte(), 0x95.toByte(), 0x1C.toByte(),
        0xD7.toByte(), 0x61.toByte(), 0xF4.toByte(), 0x5A.toByte(), 0x71.toByte(), 0xB2.toByte(), 0xD6.toByte(), 0x16.toByte(),
        0xC9.toByte(), 0x01.toByte(), 0x72.toByte(), 0xC5.toByte(), 0x29.toByte(), 0x33.toByte(), 0x34.toByte(), 0xB8.toByte(),
        0xEA.toByte(), 0x4B.toByte(), 0xFD.toByte(), 0x5F.toByte(), 0xEB.toByte(), 0xD4.toByte(), 0xDA.toByte(), 0xA8.toByte(),
        0x65.toByte(), 0x0A.toByte(), 0xF8.toByte(), 0x26.toByte(), 0xFF.toByte(), 0xBE.toByte(), 0x44.toByte(), 0x3F.toByte(),
        0x18.toByte(), 0xAA.toByte(), 0x6E.toByte(), 0x05.toByte(), 0x2E.toByte(), 0x9E.toByte(), 0x3C.toByte(), 0x02.toByte(),
        0x0E.toByte(), 0xCB.toByte(), 0x25.toByte(), 0xE2.toByte(), 0x49.toByte(), 0x78.toByte(), 0x86.toByte(), 0x0F.toByte(),
        0xE3.toByte(), 0x2F.toByte(), 0xE1.toByte(), 0x98.toByte(), 0x0C.toByte(), 0xDF.toByte(), 0xA6.toByte(), 0xD3.toByte(),
        0xA2.toByte(), 0x7E.toByte(), 0xCC.toByte(), 0x95.toByte(), 0xF1.toByte(), 0xD1.toByte(), 0xFC.toByte(), 0x20.toByte(),
        0x74.toByte(), 0x65.toByte(), 0xD2.toByte(), 0xF0.toByte(), 0x98.toByte(), 0xAB.toByte(), 0xBF.toByte(), 0xD6.toByte(),
        0xB0.toByte(), 0x75.toByte(), 0x3E.toByte(), 0x37.toByte(), 0x93.toByte(), 0xB7.toByte(), 0xA7.toByte(), 0x7F.toByte(),
        0xB6.toByte(), 0x5B.toByte(), 0x90.toByte(), 0x7C.toByte(), 0x91.toByte(), 0xF3.toByte(), 0x24.toByte(), 0xD7.toByte(),
        0xA1.toByte(), 0x13.toByte(), 0xCC.toByte(), 0xA6.toByte(), 0x5E.toByte(), 0xA1.toByte(), 0x64.toByte(), 0x23.toByte(),
        0x9F.toByte(), 0xB5.toByte(), 0xE2.toByte(), 0x20.toByte(), 0x95.toByte(), 0x29.toByte(), 0xDB.toByte(), 0xDC.toByte(),
        0x2E.toByte(), 0x3B.toByte(), 0x01.toByte(), 0x18.toByte(), 0xC2.toByte(), 0x43.toByte(), 0x8B.toByte(), 0x19.toByte(),
        0xDC.toByte(), 0xE8.toByte(), 0xEC.toByte(), 0x11.toByte(), 0x5C.toByte(), 0x26.toByte(), 0x4C.toByte(), 0xA8.toByte(),
        0xB1.toByte(), 0x4C.toByte(), 0x4B.toByte(), 0xCF.toByte(), 0xA9.toByte(), 0xAA.toByte(), 0xEF.toByte(), 0x92.toByte(),
        0xCD.toByte(), 0x8D.toByte(), 0xF7.toByte(), 0x2B.toByte(), 0xF5.toByte(), 0x91.toByte(), 0x9E.toByte(), 0x02.toByte(),
        0x8B.toByte(), 0x8D.toByte(), 0x12.toByte(), 0xEA.toByte(), 0x9C.toByte(), 0x03.toByte(), 0x95.toByte(), 0x7E.toByte(),
        0xA3.toByte(), 0xC0.toByte(), 0xEA.toByte(), 0xCD.toByte(), 0xD1.toByte(), 0x1D.toByte(), 0x64.toByte(), 0xB3.toByte(),
        0x00.toByte(), 0x6B.toByte(), 0x9B.toByte(), 0xBE.toByte(), 0x4F.toByte(), 0x4F.toByte(), 0x96.toByte(), 0x30.toByte(),
        0x9A.toByte(), 0x3D.toByte(), 0x5C.toByte(), 0xD4.toByte(), 0xC4.toByte(), 0x8C.toByte(), 0xD3.toByte(), 0xF6.toByte(),
        0xCD.toByte(), 0x3D.toByte(), 0xA0.toByte(), 0x94.toByte(), 0x54.toByte(), 0x46.toByte(), 0x91.toByte(), 0xB4.toByte(),
        0x78.toByte(), 0xE8.toByte(), 0xB3.toByte(), 0x10.toByte(), 0x6E.toByte(), 0x9E.toByte(), 0x61.toByte(), 0x3F.toByte(),
        0x38.toByte(), 0xC4.toByte(), 0x39.toByte(), 0xBB.toByte(), 0xFA.toByte(), 0x8F.toByte(), 0x69.toByte(), 0xD1.toByte(),
        0x9D.toByte(), 0xFE.toByte(), 0x9A.toByte(), 0xC9.toByte(), 0xAA.toByte(), 0x56.toByte(), 0x8F.toByte(), 0x53.toByte(),
        0x7D.toByte(), 0x50.toByte(), 0x74.toByte(), 0xE6.toByte(), 0x7B.toByte(), 0x16.toByte(), 0x26.toByte(), 0x04.toByte(),
        0xCF.toByte(), 0x47.toByte(), 0xB3.toByte(), 0x6A.toByte(), 0xD4.toByte(), 0x94.toByte(), 0xA9.toByte(), 0xF4.toByte(),
        0x42.toByte(), 0x33.toByte(), 0x90.toByte(), 0x08.toByte(), 0xA6.toByte(), 0xF8.toByte(), 0x2E.toByte(), 0xB9.toByte(),
        0xFF.toByte(), 0x48.toByte(), 0x7E.toByte(), 0xDE.toByte(), 0xFD.toByte(), 0xEF.toByte(), 0xCF.toByte(), 0x4A.toByte(),
        0x5D.toByte(), 0xD7.toByte(), 0x38.toByte(), 0xB1.toByte(), 0xDC.toByte(), 0x04.toByte(), 0xB4.toByte(), 0x29.toByte(),
        0x3D.toByte(), 0x53.toByte(), 0x06.toByte(), 0xF6.toByte(), 0xF1.toByte(), 0x3E.toByte(), 0x90.toByte(), 0x93.toByte(),
        0x0F.toByte(), 0x54.toByte(), 0xF3.toByte(), 0xC4.toByte(), 0x81.toByte(), 0x31.toByte(), 0x2B.toByte(), 0x5B.toByte(),
        0xCB.toByte(), 0x80.toByte(), 0xDE.toByte(), 0xCF.toByte(), 0xB0.toByte(), 0x17.toByte(), 0x8D.toByte(), 0xAC.toByte(),
        0x3A.toByte(), 0xA6.toByte(), 0x79.toByte(), 0xB6.toByte(), 0x3B.toByte(), 0x83.toByte(), 0xF1.toByte(), 0x39.toByte(),
        0xE5.toByte(), 0xE2.toByte(), 0x7E.toByte(), 0x5E.toByte(), 0xE8.toByte(), 0xCD.toByte(), 0xF6.toByte(), 0xED.toByte(),
        0x55.toByte(), 0x14.toByte(), 0xA0.toByte(), 0x7B.toByte(), 0x5F.toByte(), 0xC0.toByte(), 0xFC.toByte(), 0x29.toByte(),
        0x59.toByte()
    )

    /**
     * Zygisk 伴生模块与环境状态快照。
     *
     * @property bound 挑战-应答绑定校验是否通过。
     * @property wechatInstalled 伴生进程检测到的微信安装状态。
     * @property wechatAdapted 伴生进程检测到的微信版本适配状态。
     * @property wechatVersionCode 伴生进程读取到的微信 `versionCode`。
     * @property detail 失败原因或状态摘要。
     */
    data class CompanionStatus(
        val bound: Boolean,
        val wechatInstalled: Boolean,
        val wechatAdapted: Boolean,
        val wechatVersionCode: Long,
        val detail: String
    )

    /**
     * 使用内置 RSA-2048 私钥对 `<mode>:<nonce>:<pid>` 生成 `SHA256withRSA` 签名。
     *
     * @param mode 控制模式（`b` 或 `s`）。
     * @param nonce 16 位十六进制随机串。
     * @param pid 当前进程 PID。
     * @return 无填充 Base64URL 签名字符串（342 字符）。
     */
    internal fun signControlRequest(mode: String, nonce: String, pid: Int): String {
        val message = "$mode:$nonce:$pid".toByteArray(StandardCharsets.UTF_8)
        val signer = Signature.getInstance("SHA256withRSA")
        signer.initSign(decodePrivateKey())
        signer.update(message)
        val rawSig = signer.sign()
        return Base64.encodeToString(rawSig, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    /**
     * 计算伴生模块应答摘要，防止外部直接伪造空响应或常量响应。
     *
     * @param mode 控制模式。
     * @param nonce 挑战随机串。
     * @param pid 进程 PID。
     * @return 32 位小写十六进制期望应答前缀。
     */
    internal fun computeExpectedAck(mode: String, nonce: String, pid: Int): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("ack:$mode:$nonce:$pid".toByteArray(StandardCharsets.UTF_8))
        val hexChars = CharArray(32)
        val digits = "0123456789abcdef"
        for (i in 0 until 16) {
            val v = digest[i].toInt() and 0xFF
            hexChars[i * 2] = digits[v ushr 4]
            hexChars[i * 2 + 1] = digits[v and 0x0F]
        }
        return String(hexChars)
    }

    /**
     * 构造带 RSA-2048 签名的虚拟控制路径，确保未授权调用方无法触发伴生接口。
     *
     * @param mode 控制模式（`b` 绑定 / `s` 状态查询）。
     * @param nonce 16 位十六进制随机串。
     * @param pid 当前进程 PID。
     * @return 分段虚拟路径（每段长度均不超过 172 字节）。
     */
    internal fun buildSignedControlPath(mode: String, nonce: String, pid: Int): String {
        val sig = signControlRequest(mode, nonce, pid)
        val mid = sig.length / 2
        val part1 = sig.substring(0, mid)
        val part2 = sig.substring(mid)
        return "$VIRTUAL_PREFIX$mode/$nonce/$part1/$part2"
    }

    /**
     * 微信宿主进程一次性 `MODE_BIND` 校验失败时的细粒度诊断原因。
     */
    enum class ZygiskVerifyFailureReason {
        /** 校验成功，无失败原因。 */
        NONE,
        /** RSA 控制请求签名初始化或执行失败。 */
        SIGNING_FAILED,
        /** 未读取到伴生模块虚拟控制应答（常见于未安装、已禁用、未启用 Zygisk、被排除列表卸载或刷入后尚未重启）。 */
        COMPANION_NOT_DETECTED,
        /** 读取到应答但摘要不匹配（伴生模块版本不匹配、密钥不一致或应答异常）。 */
        ACK_MISMATCH
    }

    /** 微信主进程 Native 伴生绑定验签失败时的统一 Toast 提示文案。 */
    internal const val NATIVE_ATTESTATION_FAILURE_TOAST =
        "WxHelper 未加载：Zygisk 伴生模块版本不匹配或 Native 绑定校验失败，请打开 WxHelper 重新刷入伴生模块并重启手机"

    /**
     * 按伴生模块校验失败原因生成面向微信主进程用户的中文 Toast 引导文案。
     *
     * @param reason [lastVerifyFailureReason] 返回的细粒度失败原因。
     * @return 包含具体原因与“打开 WxHelper 刷入并重启手机”引导的提示文案。
     */
    fun formatHostFailureToastMessage(reason: ZygiskVerifyFailureReason): String {
        return when (reason) {
            ZygiskVerifyFailureReason.COMPANION_NOT_DETECTED ->
                "WxHelper 未加载：未检测到 Zygisk 伴生模块（可能未刷入、已禁用或尚未重启生效），请打开 WxHelper 刷入伴生模块并重启手机"
            ZygiskVerifyFailureReason.ACK_MISMATCH ->
                "WxHelper 未加载：Zygisk 伴生模块版本不匹配或绑定校验失败，请打开 WxHelper 重新刷入最新伴生模块并重启手机"
            ZygiskVerifyFailureReason.SIGNING_FAILED ->
                "WxHelper 未加载：Zygisk 伴生模块签名校验初始化失败，请打开 WxHelper 重新刷入伴生模块并重启手机"
            ZygiskVerifyFailureReason.NONE ->
                "WxHelper 未加载：Zygisk 伴生模块校验未通过，请打开 WxHelper 刷入伴生模块并重启手机"
        }
    }

    /**
     * 微信宿主进程一次性 `MODE_BIND` 验签成功后保留的非对称应答凭证。
     *
     * @property mode 控制模式（固定为 `b`）。
     * @property nonce 本次挑战使用的 16 位十六进制随机串。
     * @property pid 当前宿主进程 PID。
     * @property ack 伴生模块返回的 32 位十六进制应答摘要。
     */
    internal data class ZygiskHostAttestation(
        val mode: String,
        val nonce: String,
        val pid: Int,
        val ack: String
    )

    @Volatile
    private var lastHostAttestation: ZygiskHostAttestation? = null

    @Volatile
    private var lastVerifyFailureReason: ZygiskVerifyFailureReason = ZygiskVerifyFailureReason.NONE

    /**
     * 返回最近一次调用 [verifyZygiskCompanion] 的失败诊断原因。
     *
     * @return 最近一次失败原因枚举；若校验已通过则返回 [ZygiskVerifyFailureReason.NONE]。
     */
    fun lastVerifyFailureReason(): ZygiskVerifyFailureReason = lastVerifyFailureReason

    /**
     * 返回当前进程最近一次通过的 Zygisk 宿主绑定凭证，供 `ModuleShieldGuard` 提交给 Native 层做密码学强绑定。
     *
     * @return 校验通过且 PID 一致的凭证；未绑定或 PID 漂移时返回 null。
     */
    internal fun currentHostAttestation(): ZygiskHostAttestation? {
        val current = lastHostAttestation ?: return null
        return if (current.pid == Process.myPid()) current else null
    }

    /**
     * 执行 Zygisk 伴生模块非对称签名挑战-应答校验（微信进程内一次性有效）。
     *
     * 校验通过后同步缓存一次性应答凭证，避免后续四层护盾重复消耗 `MODE_BIND`；
     * 校验失败时记录细粒度 [ZygiskVerifyFailureReason] 供主进程提示具体原因。
     *
     * @return 校验通过返回 true；伴生模块缺失、未适配或未授权返回 false。
     */
    fun verifyZygiskCompanion(): Boolean {
        val pid = Process.myPid()
        val nonce = generateNonce()
        val path = runCatching { buildSignedControlPath(MODE_BIND, nonce, pid) }.getOrNull()
            ?: run {
                lastHostAttestation = null
                lastVerifyFailureReason = ZygiskVerifyFailureReason.SIGNING_FAILED
                return false
            }
        val expectedAck = computeExpectedAck(MODE_BIND, nonce, pid)
        val actual = readControlText(path) ?: run {
            lastHostAttestation = null
            lastVerifyFailureReason = ZygiskVerifyFailureReason.COMPANION_NOT_DETECTED
            return false
        }
        val matched = actual == expectedAck
        if (matched) {
            lastHostAttestation = ZygiskHostAttestation(mode = MODE_BIND, nonce = nonce, pid = pid, ack = actual)
            lastVerifyFailureReason = ZygiskVerifyFailureReason.NONE
        } else {
            lastHostAttestation = null
            lastVerifyFailureReason = ZygiskVerifyFailureReason.ACK_MISMATCH
        }
        return matched
    }

    /**
     * 在模块自身主界面进程中读取带签名鉴权的伴生模块状态摘要。
     *
     * @return 绑定状态与伴生模块采集到的版本适配信息。
     */
    fun queryCompanionStatus(): CompanionStatus {
        val pid = Process.myPid()
        val nonce = generateNonce()
        val path = runCatching { buildSignedControlPath(MODE_STATUS, nonce, pid) }.getOrNull()
            ?: return CompanionStatus(false, false, false, 0L, "签名初始化失败")
        val expectedAck = computeExpectedAck(MODE_STATUS, nonce, pid)
        val raw = readControlText(path).orEmpty()
        if (!raw.startsWith("$expectedAck;")) {
            return CompanionStatus(
                bound = false,
                wechatInstalled = false,
                wechatAdapted = false,
                wechatVersionCode = 0L,
                detail = "未检测到 Zygisk 伴生模块或鉴权失败"
            )
        }

        val kv = parseKeyValues(raw.removePrefix("$expectedAck;"))
        return CompanionStatus(
            bound = true,
            wechatInstalled = kv["wechat_installed"] == "1",
            wechatAdapted = kv["wechat_adapted"] == "1",
            wechatVersionCode = kv["wechat_vc"]?.toLongOrNull() ?: 0L,
            detail = "已绑定 Zygisk 伴生模块"
        )
    }

    /**
     * 解析伴生模块返回的 `key=value;...` 状态文本。
     *
     * @param raw 原始状态文本。
     * @return 键值映射表。
     */
    internal fun parseKeyValues(raw: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        for (part in raw.split(';')) {
            val idx = part.indexOf('=')
            if (idx <= 0) continue
            result[part.substring(0, idx).trim()] = part.substring(idx + 1).trim()
        }
        return result
    }

    /**
     * 从伴生模块虚拟控制路径读取 UTF-8 应答文本。
     *
     * 优先通过 `Os.open` 以只读句柄读取，并在关闭前校验 `fd.valid()` 防止与 `FileInputStream.close()`
     * 触发重复关闭竞态；若 `Os.open` 不可用（例如 JVM 单测环境），则降级为显式 UTF-8 文件读取。
     *
     * @param path 带 RSA-2048 签名的虚拟控制路径。
     * @return 去除首尾空白后的应答文本；路径不存在、鉴权失败或读取异常时返回 `null`。
     */
    private fun readControlText(path: String): String? {
        return runCatching {
            val fd = Os.open(path, OsConstants.O_RDONLY, 0)
            try {
                FileInputStream(fd).bufferedReader(StandardCharsets.UTF_8).use { it.readText().trim() }
            } finally {
                if (fd.valid()) {
                    runCatching { Os.close(fd) }
                }
            }
        }.getOrElse {
            runCatching { File(path).readText(StandardCharsets.UTF_8).trim() }.getOrNull()
        }
    }

    /**
     * 将 XOR 掩码存放的 PKCS#8 字节数组在内存中临时还原为 RSA-2048 私钥，并在 `finally` 中清零明文缓冲。
     *
     * @return 用于签名控制请求的 [PrivateKey] 实例。
     */
    private fun decodePrivateKey(): PrivateKey {
        val raw = ByteArray(encPrivKey.size)
        for (i in raw.indices) {
            raw[i] = (encPrivKey[i].toInt() xor privMask[i].toInt()).toByte()
        }
        return try {
            KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(raw))
        } finally {
            raw.fill(0)
        }
    }

    /**
     * 使用 [SecureRandom] 生成 16 位小写十六进制一次性挑战随机串（8 字节熵），与区域设置无关。
     *
     * @return 长度恒为 16 的小写十六进制字符串。
     */
    internal fun generateNonce(): String {
        val bytes = ByteArray(8)
        random.nextBytes(bytes)
        val hexChars = CharArray(16)
        val digits = "0123456789abcdef"
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            hexChars[i * 2] = digits[v ushr 4]
            hexChars[i * 2 + 1] = digits[v and 0x0F]
        }
        return String(hexChars)
    }
}

/**
 * 本模块自身的 LSPosed 激活状态探测钩子。
 *
 * `WeChatHookEntry` 在加载到模块自身进程时 Hook [isLspModuleActive] 返回 `true`，
 * 供 [com.mfxiao.wxhelper.MainActivity] 准确判断 LSPosed 框架是否已启用本模块。
 */
object WxHelperSelfStatus {
    /**
     * 返回 LSPosed 模块是否已激活（未 Hook 时默认返回 `false`）。
     *
     * @return 已激活返回 true。
     */
    @JvmStatic
    fun isLspModuleActive(): Boolean = false
}
