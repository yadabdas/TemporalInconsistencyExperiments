import java.nio.file.*;
import jdk.internal.org.objectweb.asm.*;
import static jdk.internal.org.objectweb.asm.Opcodes.*;

// Write probe-only copies into a separate classpath directory. Never change the cached jars.
class Weave {
    public static void main(String[] args) throws Exception {
        for (String path : new String[]{
                "core5/concurrent/ComplexFuture", "client5/http/impl/async/InternalHttpAsyncExecRuntime",
                "client5/http/impl/async/HttpAsyncMainClientExec$1",
                "client5/http/impl/async/AsyncConnectExec","core5/concurrent/ComplexCancellable"}) {
            String cls = "org/apache/hc/" + path;
            var reader = new ClassReader(cls);
            var out = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
            String label = path.substring(path.lastIndexOf('/') + 1);
            reader.accept(new ClassVisitor(ASM9, out) {
                public MethodVisitor visitMethod(int flags, String name, String desc, String sig, String[] exceptions) {
                    return new MethodVisitor(ASM9, super.visitMethod(flags,name,desc,sig,exceptions)) {
                        void probe(String method,String descriptor) {
                            super.visitMethodInsn(INVOKESTATIC,"Probe",method,descriptor,false);
                        }
                        public void visitCode() {
                            super.visitCode();
                            if (name.equals("cancel") || name.equals("discardEndpoint") || name.equals("releaseEndpoint")
                                    || name.startsWith("lambda$startExecution")) {
                                visitLdcInsn(label + "." + name);
                                probe("log","(Ljava/lang/String;)V");
                            }
                        }
                        public void visitInsn(int op) {
                            if (op == ARETURN && desc.endsWith("/Cancellable;")) {
                                super.visitInsn(DUP);
                                visitLdcInsn(name);
                                probe("tag","(Ljava/lang/Object;Ljava/lang/String;)V");
                            }
                            if (op == IRETURN && name.equals("cancel")) {
                                super.visitInsn(DUP);
                                visitLdcInsn(label);
                                probe("result","(ZLjava/lang/String;)V");
                            }
                            super.visitInsn(op);
                        }
                        boolean skip;
                        public void visitMethodInsn(int op,String owner,String method,String descriptor,boolean itf) {
                            if (skip) {
                                if(!method.equals("setDependency"))throw new AssertionError();
                                skip=false;
                                return;
                            }
                            if (args.length==2 && label.equals("AsyncConnectExec") && method.equals("connectEndpoint")) {
                                probe("connect","(Lorg/apache/hc/core5/concurrent/CancellableDependency;Lorg/apache/hc/client5/http/async/AsyncExecRuntime;Lorg/apache/hc/client5/http/protocol/HttpClientContext;Lorg/apache/hc/core5/concurrent/FutureCallback;)V");
                                skip=true;
                                return;
                            }
                            if (label.equals("ComplexFuture") && name.equals("setDependency")
                                    && owner.equals("java/util/concurrent/atomic/AtomicReference") && method.equals("set")) {
                                probe("write","(Ljava/util/concurrent/atomic/AtomicReference;Ljava/lang/Object;)V");
                                return;
                            }
                            boolean propagate = label.equals("ComplexFuture") && name.equals("cancel")
                                    && owner.endsWith("/Cancellable") && method.equals("cancel");
                            if (propagate) {
                                super.visitInsn(DUP);
                                probe("target","(Ljava/lang/Object;)V");
                            }
                            super.visitMethodInsn(op,owner,method,descriptor,itf);
                            if (propagate) {
                                super.visitInsn(DUP);
                                visitLdcInsn("nested");
                                probe("result","(ZLjava/lang/String;)V");
                            }
                        }
                    };
                }
            },0);
            Path file = Path.of(args[0], cls+".class");
            Files.createDirectories(file.getParent());
            Files.write(file,out.toByteArray());
        }
    }
}
