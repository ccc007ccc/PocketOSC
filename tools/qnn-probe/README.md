# 在 OnePlus PJZ110 上验证 InstantHMR

仅供本地非商业研究。先核对 [InstantHMR 权重条款](https://github.com/Naturalpad-studio/InstantHMR#licence)、[SAM License](https://github.com/Naturalpad-studio/InstantHMR/blob/6b187eada5cf1deac6a2eaa1a85edcad7bfba660/LICENSE-SAM) 和高通运行库许可。所有命令均从仓库根目录的 Termux 执行。第一条在真实 Ubuntu chroot 内下载、校验并交叉编译，其余运行 Android 二进制。下载及生成文件留在已忽略的 `.local/qnn/`。脚本只给探针进程设置库路径。

    ubuntu bash tools/qnn-probe/prepare.sh
    sh tools/qnn-probe/run.sh instanthmr-medium-fit1.onnx
    sh tools/qnn-probe/run.sh --cpu instanthmr-medium-fit1.onnx
    sh tools/qnn-probe/run.sh --cpu mhr-body.onnx

2026-12-25，Android 16 / SM8750，ORT Android 1.30.0，QNN EP 2.9.0，QAIRT 2.53.0。Fit1 用合成渐变图，身体图用独立的零参数。每个进程创建一个会话，记录首次和后续五次的中位耗时，每次检查输出为有限数。HTP 模式禁用 CPU 回退，额外检查 ORT 图分配。节点数指运行时优化后的分配记录。

| 图与后端 | 分配节点 | 会话创建 ms | 首次 ms | 后五次中位 ms |
|---|---:|---:|---:|---:|
| Medium Fit1，QNN HTP burst | 2246 | 4464.40 | 4.12 | 3.22 |
| Medium Fit1，CPU | 2259 | 661.91 | 83.65 | 79.73 |
| MHR body，CPU | 674 | 108.91 | 8.44 | 5.10 |

命令行环境需要 DSP 搜索路径和厂商 RPC 库，系统库需排在厂商库前面。仅设置本地库目录时复现过 QNN_DEVICE_ERROR_INVALID_CONFIG。固定 batch 为 1 的身体图在 HTP 准备超过 8 分钟仍未完成，已中止，不能据此断定算子不支持。实际应用先用 CPU 解码。上述耗时不含检测、相机、发送或长时间发热测试。
