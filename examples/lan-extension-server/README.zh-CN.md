# 局域网扩展服务端示例

这是一个只依赖 JDK 的 TCP 服务端参考实现，用来说明如何完成 PocketOSC 局域网扩展握手、长度前缀 packet 和翻译响应。它包含三条词典映射，不是正式翻译引擎，也不实现语音识别。

在项目规定的 Ubuntu chroot 中运行测试或启动服务：

```sh
gradle --no-daemon test
gradle --no-daemon run --args='--bind 192.168.1.20 --port 47470'
```

把地址替换成服务端所在局域网接口的地址。服务默认绑定回环地址，显式指定局域网地址后才会接受其他设备连接。PocketOSC 通过 `_pocketosc-ext._tcp.` DNS-SD 服务类型发现提供方。DNS-SD TXT 记录应包含 `id`、`name`、`version`、`api`、`caps`、`runtime` 和可选的 `langs` 字段。示例服务的记录值如下：

```text
id=org.pocketosc.extension.dictionary-lan-demo
name=PocketOSC LAN Dictionary Demo
version=1.0.0
api=1
caps=translation
runtime=offline,lan
langs=en-US,zh-CN
```

该项目只实现 TCP 部分。DNS-SD 发布由宿主环境的 mDNS 实现负责，服务端监听端口必须与 DNS-SD 记录中的端口一致。传输为明文 TCP，示例只应用于可信局域网。
