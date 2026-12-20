// SPDX-License-Identifier: GPL-3.0-only
// Onionz Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
import java.io.*;import java.nio.file.*;import java.util.*;import java.util.zip.*;
import org.jf.dexlib2.*;import org.jf.dexlib2.iface.*;import org.jf.dexlib2.iface.value.*;import org.jf.dexlib2.writer.pool.DexPool;import org.jf.dexlib2.writer.io.FileDataStore;import org.objectweb.asm.*;
import org.jf.dexlib2.immutable.*;import org.jf.dexlib2.immutable.instruction.*;import org.jf.dexlib2.immutable.reference.*;
/** Offline API headers/DEX composition. One audited resource-locator override. */
public final class TorEngineTools {
 static int resourceOverrides=0;
 static ClassDef apkResources(ClassDef cls){
  if(!cls.getType().equals("Lorg/mozilla/gecko/GeckoThread;"))return cls;
  List<Method> methods=new ArrayList<>();
  for(Method m:cls.getDirectMethods()){
   if(!m.getName().equals("extractOmnijar")){methods.add(m);continue;}
   if(!m.getReturnType().equals("Ljava/io/File;")||!m.getParameterTypes().equals(Collections.singletonList("Landroid/content/Context;"))||(m.getAccessFlags()&8)==0)throw new IllegalStateException("Unexpected engine resource helper signature");
   boolean privateStorage=false;for(var i:m.getImplementation().getInstructions())if(i instanceof org.jf.dexlib2.iface.instruction.ReferenceInstruction&&((org.jf.dexlib2.iface.instruction.ReferenceInstruction)i).getReference().toString().contains("Context;->getNoBackupFilesDir"))privateStorage=true;
   if(!privateStorage)throw new IllegalStateException("Pinned resource helper no longer uses private storage; review override");
   var file=new ImmutableTypeReference("Ljava/io/File;");
   var path=new ImmutableMethodReference("Landroid/content/Context;","getPackageResourcePath",Collections.emptyList(),"Ljava/lang/String;");
   var init=new ImmutableMethodReference("Ljava/io/File;","<init>",Collections.singletonList("Ljava/lang/String;"),"V");
   var body=new ImmutableMethodImplementation(3,Arrays.asList(
    new ImmutableInstruction21c(Opcode.NEW_INSTANCE,0,file),
    new ImmutableInstruction35c(Opcode.INVOKE_VIRTUAL,1,2,0,0,0,0,path),
    new ImmutableInstruction11x(Opcode.MOVE_RESULT_OBJECT,1),
    new ImmutableInstruction35c(Opcode.INVOKE_DIRECT,2,0,1,0,0,0,init),
    new ImmutableInstruction11x(Opcode.RETURN_OBJECT,0)),Collections.emptyList(),Collections.emptyList());
   methods.add(new ImmutableMethod(m.getDefiningClass(),m.getName(),m.getParameters(),m.getReturnType(),m.getAccessFlags(),m.getAnnotations(),m.getHiddenApiRestrictions(),body));resourceOverrides++;
  }
  return new ImmutableClassDef(cls.getType(),cls.getAccessFlags(),cls.getSuperclass(),cls.getInterfaces(),cls.getSourceFile(),cls.getAnnotations(),cls.getStaticFields(),cls.getInstanceFields(),methods,cls.getVirtualMethods());
 }
 static String name(String descriptor){return descriptor.substring(1,descriptor.length()-1);}
 static Object constant(EncodedValue v){if(v instanceof IntEncodedValue)return ((IntEncodedValue)v).getValue();if(v instanceof LongEncodedValue)return ((LongEncodedValue)v).getValue();if(v instanceof FloatEncodedValue)return ((FloatEncodedValue)v).getValue();if(v instanceof DoubleEncodedValue)return ((DoubleEncodedValue)v).getValue();if(v instanceof StringEncodedValue)return ((StringEncodedValue)v).getValue();if(v instanceof BooleanEncodedValue)return ((BooleanEncodedValue)v).getValue()?1:0;if(v instanceof ByteEncodedValue)return (int)((ByteEncodedValue)v).getValue();if(v instanceof ShortEncodedValue)return (int)((ShortEncodedValue)v).getValue();if(v instanceof CharEncodedValue)return (int)((CharEncodedValue)v).getValue();return null;}
 public static void main(String[] args)throws Exception{
  File apk=new File(args[1]);MultiDexContainer<? extends DexFile> container=DexFileFactory.loadDexContainer(apk,null);
  if(args[0].equals("headers")){
   Map<String,ClassDef> classes=new TreeMap<>();for(String entry:container.getDexEntryNames())for(ClassDef c:container.getEntry(entry).getDexFile().getClasses())classes.put(name(c.getType()),c);
   Map<String,List<String>> inner=new HashMap<>();for(String n:classes.keySet()){int dollar=n.lastIndexOf('$');if(dollar>0)inner.computeIfAbsent(n.substring(0,dollar),k->new ArrayList<>()).add(n);}
   try(ZipOutputStream out=new ZipOutputStream(new FileOutputStream(args[2]))){for(Map.Entry<String,ClassDef> entry:classes.entrySet()){
    String n=entry.getKey();ClassDef c=entry.getValue();ClassWriter cw=new ClassWriter(ClassWriter.COMPUTE_MAXS);String sup=c.getSuperclass()==null?null:name(c.getSuperclass());
    cw.visit(org.objectweb.asm.Opcodes.V11,c.getAccessFlags()&0xFFFF,n,null,sup,c.getInterfaces().stream().map(TorEngineTools::name).toArray(String[]::new));
    Set<String> inners=new LinkedHashSet<>(inner.getOrDefault(n,Collections.emptyList()));if(n.contains("$"))inners.add(n);
    for(String member:inners){int d=member.lastIndexOf('$');String shortName=member.substring(d+1);int access=classes.get(member).getAccessFlags()&0xFFFF;
     for(Annotation ann:classes.get(member).getAnnotations())if(ann.getType().equals("Ldalvik/annotation/InnerClass;"))for(AnnotationElement el:ann.getElements())if(el.getName().equals("accessFlags"))access=((IntEncodedValue)el.getValue()).getValue()&0xFFFF;
     cw.visitInnerClass(member,member.substring(0,d),shortName,access);}
    for(Field f:c.getFields())cw.visitField(f.getAccessFlags()&0xFFFF,f.getName(),f.getType(),null,constant(f.getInitialValue())).visitEnd();
    for(Method m:c.getMethods()){
     StringBuilder desc=new StringBuilder("(");for(CharSequence p:m.getParameterTypes())desc.append(p);desc.append(')').append(m.getReturnType());int access=m.getAccessFlags()&0xFFFF;
     MethodVisitor mv=cw.visitMethod(access,m.getName(),desc.toString(),null,null);
     if((access&(org.objectweb.asm.Opcodes.ACC_ABSTRACT|org.objectweb.asm.Opcodes.ACC_NATIVE))==0){mv.visitCode();if(m.getName().equals("<init>")){mv.visitVarInsn(org.objectweb.asm.Opcodes.ALOAD,0);mv.visitMethodInsn(org.objectweb.asm.Opcodes.INVOKESPECIAL,sup,"<init>","()V",false);mv.visitInsn(org.objectweb.asm.Opcodes.RETURN);}else{switch(Type.getReturnType(desc.toString()).getSort()){case Type.VOID:mv.visitInsn(org.objectweb.asm.Opcodes.RETURN);break;case Type.LONG:mv.visitInsn(org.objectweb.asm.Opcodes.LCONST_0);mv.visitInsn(org.objectweb.asm.Opcodes.LRETURN);break;case Type.FLOAT:mv.visitInsn(org.objectweb.asm.Opcodes.FCONST_0);mv.visitInsn(org.objectweb.asm.Opcodes.FRETURN);break;case Type.DOUBLE:mv.visitInsn(org.objectweb.asm.Opcodes.DCONST_0);mv.visitInsn(org.objectweb.asm.Opcodes.DRETURN);break;case Type.OBJECT:case Type.ARRAY:mv.visitInsn(org.objectweb.asm.Opcodes.ACONST_NULL);mv.visitInsn(org.objectweb.asm.Opcodes.ARETURN);break;default:mv.visitInsn(org.objectweb.asm.Opcodes.ICONST_0);mv.visitInsn(org.objectweb.asm.Opcodes.IRETURN);}}mv.visitMaxs(0,0);mv.visitEnd();}
    }cw.visitEnd();out.putNextEntry(new ZipEntry(n+".class"));out.write(cw.toByteArray());out.closeEntry();
   }}System.out.println("Wrote compile-only headers for "+classes.size()+" original runtime classes");
  }else if(args[0].equals("filter")){
   Set<String> excluded=new HashSet<>(Files.readAllLines(Paths.get(args[2])));File dir=new File(args[3]);dir.mkdirs();int i=1,kept=0,removed=0;
   for(String entry:container.getDexEntryNames()){
    DexFile source=container.getEntry(entry).getDexFile();DexPool pool=new DexPool(source.getOpcodes());for(ClassDef c:source.getClasses()){
     if(excluded.contains(c.getType())){removed++;continue;}pool.internClass(apkResources(c));kept++;
    }File output=new File(dir,i==1?"classes.dex":"classes"+i+".dex");FileDataStore data=new FileDataStore(output);try{pool.writeTo(data);}finally{data.close();}i++;
   }if(resourceOverrides!=1)throw new IllegalStateException("Expected exactly one APK resource locator override");System.out.println("Retained "+kept+" engine classes; removed "+removed+" duplicate dependency classes; exactly one APK resource locator override");
  }else if(args[0].equals("relocate")){
   // Gives the app's own Kotlin, jsoup and annotation classes a private package so they cannot replace the
   // engine's separately optimised copies of the same libraries, and the engine keeps its own.
   final String[] shared={"Lkotlin/","Lorg/jsoup/","Lorg/intellij/","Lorg/jetbrains/"};
   final String home="Luk/jj/onionzpro/internal/";
   Set<String> own=new HashSet<>();for(String entry:container.getDexEntryNames())for(ClassDef c:container.getEntry(entry).getDexFile().getClasses())own.add(c.getType());
   final java.util.function.Function<String,String> move=t->{for(String p:shared)if(t.startsWith(p)&&own.contains(t))return home+t.substring(1);return t;};
   final Map<String,String> names=new HashMap<>();for(String t:own){String m=move.apply(t);if(!m.equals(t))names.put(t.substring(1,t.length()-1).replace('/','.'),m.substring(1,m.length()-1).replace('/','.'));}
   org.jf.dexlib2.rewriter.DexRewriter rewriter=new org.jf.dexlib2.rewriter.DexRewriter(new org.jf.dexlib2.rewriter.RewriterModule(){
    @Override public org.jf.dexlib2.rewriter.Rewriter<String> getTypeRewriter(org.jf.dexlib2.rewriter.Rewriters r){return new org.jf.dexlib2.rewriter.TypeRewriter(){@Override protected String rewriteUnwrappedType(String t){return move.apply(t);}};}
    @Override public org.jf.dexlib2.rewriter.Rewriter<org.jf.dexlib2.iface.instruction.Instruction> getInstructionRewriter(org.jf.dexlib2.rewriter.Rewriters r){return new org.jf.dexlib2.rewriter.InstructionRewriter(r){@Override public org.jf.dexlib2.iface.instruction.Instruction rewrite(org.jf.dexlib2.iface.instruction.Instruction i){
     org.jf.dexlib2.iface.instruction.Instruction x=super.rewrite(i);
     if(x instanceof org.jf.dexlib2.iface.instruction.ReferenceInstruction&&((org.jf.dexlib2.iface.instruction.ReferenceInstruction)x).getReferenceType()==org.jf.dexlib2.ReferenceType.STRING){
      String v=((org.jf.dexlib2.iface.reference.StringReference)((org.jf.dexlib2.iface.instruction.ReferenceInstruction)x).getReference()).getString();String m=names.get(v);
      if(m!=null){int reg=((org.jf.dexlib2.iface.instruction.OneRegisterInstruction)x).getRegisterA();return new ImmutableInstruction31c(Opcode.CONST_STRING_JUMBO,reg,new ImmutableStringReference(m));}
     }return x;}};}
   });
   File dir=new File(args[2]);dir.mkdirs();int i=1,moved=0;for(String t:own)if(!move.apply(t).equals(t))moved++;
   for(String entry:container.getDexEntryNames()){
    DexFile source=rewriter.getDexFileRewriter().rewrite(container.getEntry(entry).getDexFile());DexPool pool=new DexPool(source.getOpcodes());
    for(ClassDef c:source.getClasses())pool.internClass(c);
    File output=new File(dir,i==1?"classes.dex":"classes"+i+".dex");FileDataStore data=new FileDataStore(output);try{pool.writeTo(data);}finally{data.close();}i++;
   }System.out.println("Relocated "+moved+" app library classes under "+home);
  }else throw new IllegalArgumentException("headers, filter or relocate required");
 }
}
