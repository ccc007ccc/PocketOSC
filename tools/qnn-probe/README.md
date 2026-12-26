# 在 OnePlus PJZ110 上验证 InstantHMR

这里的命令行探针仅供本地非商业研究。安装或构建 PocketOSC 请看[中文使用说明](../../README.zh-CN.md)和[许可清单](../../app/src/main/assets/FIT1-NOTICES.md)。只构建应用时运行 `bash tools/qnn-probe/fetch.sh` 即可备齐推理运行库和许可。模型在应用内按需下载。不要单独分发高通运行库。

以下探针命令均从仓库根目录的 Termux 执行。第一条在真实 Ubuntu chroot 内调用下载脚本、校验并交叉编译，其余运行 Android 二进制。下载及生成文件留在已忽略的 `.local/qnn/`。脚本只给探针进程设置库路径。

    ubuntu bash tools/qnn-probe/prepare.sh
    sh tools/qnn-probe/run.sh instanthmr-medium-fit1.onnx
    sh tools/qnn-probe/run.sh --cpu instanthmr-medium-fit1.onnx
    sh tools/qnn-probe/run.sh --threads 6 mhr-body.onnx
    sh tools/qnn-probe/run.sh --gpu mhr-body.onnx
    sh tools/qnn-probe/run.sh --nnapi-allow-partial mhr-body.onnx

2026-12-26，Android 16 / SM8750，ORT Android 1.30.0，QNN EP 2.9.0，QAIRT 2.53.0。Fit1 用合成渐变图，身体图用独立的零参数。每个进程创建一个会话，预热 5 次，记录 51 次，每次检查输出为有限数。HTP 模式禁用 CPU 回退，额外检查 ORT 图分配。节点数指运行时优化后的分配记录。

准备脚本传入 `--probe`，另取 Fit1 主网络和 MHR 身体图。应用内的 EfficientDet Lite0 FP16 检测器由 MediaPipe 的 LiteRT GPU 委托运行，和探针枚举的 QNN 设备分开。应用检测图、主网络和身体图的组合耗时见[真机记录](../../docs/validation.zh-CN.md)。

## 身体图线程对照

线程模式校验与应用下载内容相同的 `mhr-body.onnx`，固定 batch 1，关闭线程自旋，只请求 `joints_3d`。按以下顺序串行测量，去掉每个进程的前 5 次，合并每档 255 个样本，取最近秩百分位。单次会话耗时会随调度、发热与后台负载变化。

    for n in 1 2 4 6 8  8 6 4 2 1  4 8 1 6 2  2 6 1 8 4  6 1 8 2 4; do
        sh tools/qnn-probe/run.sh --threads "$n" mhr-body.onnx || break
    done

| ORT 线程数 | P50 ms | P95 ms |
|---:|---:|---:|
| 1 | 7.940 | 8.743 |
| 2 | 6.412 | 7.506 |
| 4 | 5.586 | 7.285 |
| 6 | 5.001 | 6.602 |
| 8 | 5.232 | 7.503 |

本次 Fit1 主网络独立运行，HTP burst 分配 2246 个节点，P50 / P95 为 3.47 / 3.64 ms。QNN 枚举没有返回 GPU 设备。允许分区的 NNAPI 实验使用默认 ORT 线程设置并请求身体图的全部输出，644 个节点交给 NNAPI，30 个留给 ORT CPU，P50 / P95 为 94.33 / 119.77 ms。该实验没有确认 NNAPI 选用的硬件，不能用于 GPU 排名。只允许 NNAPI 分配时用 `--nnapi`，存在残留 CPU 节点即报错。

## 早期记录

2026-12-25 的探针仅统计首次之后 5 次，CPU 使用默认线程设置，身体图请求全部输出。

| 图与后端 | 分配节点 | 会话创建 ms | 首次 ms | 后五次中位 ms |
|---|---:|---:|---:|---:|
| Medium Fit1，QNN HTP burst | 2246 | 4464.40 | 4.12 | 3.22 |
| Medium Fit1，CPU | 2259 | 661.91 | 83.65 | 79.73 |
| MHR body，CPU | 674 | 108.91 | 8.44 | 5.10 |

命令行环境需要 DSP 搜索路径和厂商 RPC 库，系统库需排在厂商库前面。仅设置本地库目录时复现过 QNN_DEVICE_ERROR_INVALID_CONFIG。固定 batch 为 1 的身体图在 HTP 准备超过 8 分钟仍未完成，已中止，不能据此断定算子不支持。实际应用先用 CPU 解码。上述耗时不含检测、相机、发送或长时间发热测试。
