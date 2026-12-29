import Virtualization
func path(_ name:String)->URL { URL(fileURLWithPath:FileManager.default.currentDirectoryPath+"/"+name) }
class Delegate:NSObject,VZVirtualMachineDelegate {
 func guestDidStop(_ virtualMachine: VZVirtualMachine){exit(0)}
 func virtualMachine(_ virtualMachine: VZVirtualMachine, didStopWithError error: Error){print(error);exit(1)}
}
let config=VZVirtualMachineConfiguration()
let loader=VZLinuxBootLoader(kernelURL:path("kernel"))
loader.initialRamdiskURL=path("ramdisk")
loader.commandLine="console=hvc0 quiet panic=-1 rdinit=/init temporal.guest=1"
config.bootLoader=loader
config.cpuCount=4
config.memorySize=4*1024*1024*1024
config.entropyDevices=[VZVirtioEntropyDeviceConfiguration()]
let port=VZVirtioConsoleDeviceSerialPortConfiguration()
port.attachment=VZFileHandleSerialPortAttachment(fileHandleForReading:nil,fileHandleForWriting:.standardOutput)
config.serialPorts=[port]
try config.validate()
let vm=VZVirtualMachine(configuration:config)
let delegate=Delegate()
vm.delegate=delegate
vm.start { result in if case let .failure(e)=result {print(e);exit(1)} }
dispatchMain()
