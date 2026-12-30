package io.pocketosc.quest

// Both readers use exactly these KGSL files. Keep all shell code constant: no values from
// the UI, the device properties or ADB packets are ever assembled into a command.
private const val GPU_READER = $$"""
    read_gpu() {
        pct= tail=
        read -r pct tail < /sys/class/kgsl/kgsl-3d0/gpu_busy_percentage
        case "$tail" in
            ""|%) case "${pct%\%}" in
                [0-9]|[0-9][0-9]|100) echo "${pct%\%}"; return ;;
            esac ;;
        esac
        /system/bin/awk 'NR==1 && NF==2 && $1~/^[0-9]+$/ && $2~/^[0-9]+$/ && $2>0 && $1<=$2 {
            print int(100*$1/$2+0.5)
        }' /sys/class/kgsl/kgsl-3d0/gpubusy
    }
"""

// A single target-side su session reads only the GPU name and usage. It receives a fixed
// tick on a private pipe. Closing the pipe or losing ticks terminates the reader.
private val gpuWorker = $$"""
    $$GPU_READER
    echo "ready:$(/system/bin/cat /sys/class/kgsl/kgsl-3d0/gpu_model 2>/dev/null)" || exit
    while IFS= read -r -t 4 tick && [ "$tick" = sample ]; do
        value=$(read_gpu)
        [ -n "$value" ] || exit
        echo "$value" || exit
    done
""".trim().replace("'", "'\\''")

// Android's mksh coprocess keeps the authorization dialog off the CPU/RAM sampling path.
// Wait for readiness before writing any ticks. A late or failed response ends the fallback,
// so an old GPU measurement can never be reused in the next sample. Keep the read end
// on fd 8: mksh drops the coprocess handle when a direct read -p times out.
internal val sampleCommand = $$"""
    $$GPU_READER
    fallback=new
    echo model=$(getprop ro.product.model)
    echo soc=$(getprop ro.soc.model)
    echo renderer=$(cat /sys/class/kgsl/kgsl-3d0/gpu_model 2>/dev/null)
    echo android=$(getprop ro.build.version.release)
    echo cores=$(grep -c '^cpu[0-9]' /proc/stat)
    while true; do
        echo cpu=$(head -1 /proc/stat)
        awk '/^Mem(Total|Available):/ {print substr($1,1,length($1)-1) "=" $2}' /proc/meminfo
        gpu=
        if [ "$fallback" != active ]; then gpu=$(read_gpu 2>/dev/null); fi
        if [ -z "$gpu" ] && [ "$fallback" = new ]; then
            fallback=off
            if [ -n "$KSH_VERSION" ] && command -v su >/dev/null 2>&1; then
                su -c '$$gpuWorker' 2>/dev/null |&
                exec 8<&p
                fallback=waiting
                retries=12
            fi
        fi
        if [ "$fallback" = waiting ]; then
            if IFS= read -r -u8 -t 0.1 line 2>/dev/null; then
                fallback=off
                case "$line" in
                    ready:*) fallback=active; echo "gpuModel=${line#ready:}" ;;
                esac
            elif [ "$?" -le 1 ] || [ $((--retries)) -eq 0 ]; then
                fallback=off
            fi
            if [ "$fallback" = off ]; then exec 8<&-; fi
        fi
        if [ "$fallback" = active ]; then
            if [ -z "$gpu" ] && { print -p sample && IFS= read -r -u8 -t 0.2 line; } 2>/dev/null; then
                gpu=$line
            else
                fallback=off
                exec 8<&-
                print -p stop 2>/dev/null
            fi
        fi
        echo "gpu=$gpu"
        echo END
        sleep 1
    done
""".trimIndent()
