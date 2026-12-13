# 真机环境

## 设备

- 型号：OPPO CPH2415
- 产品设备：OP5552L1
- 序列号：`bdc9f62`
- SoC：SM8475
- Android：15
- ABI：arm64-v8a

## CPU

- CPU 0-3：ARM part `0xd46`，Cortex-A510
- CPU 4-6：ARM part `0xd47`，Cortex-A710
- CPU 7：ARM part `0xd48`，Cortex-X2

`/proc/cpuinfo` Features：

```text
fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics fphp asimdhp
cpuid asimdrdm jscvt fcma lrcpc dcpop sha3 sm3 sm4 asimddp sha512
asimdfhm dit uscat ilrcpc flagm sb paca pacg dcpodp flagm2 frint i8mm bti
```

## 当前 App

- 包名：`com.booknext.app`
- versionCode：451
- versionName：3.0.451
- 测试包安装时间：2026-12-13 11:11:28

## 构建

- JDK：21.0.2
- Gradle：8.7
- NDK：27.2.12479018
- CMake：3.22.1
- Ninja：Android SDK 自带
