package dev.minecraftmcp;

import com.google.gson.JsonElement;
import java.util.*;
import static java.lang.Math.*;
import static dev.minecraftmcp.MinecraftMcp.check;

final class Formula {
    interface Expr { double eval(); }
    private final Map<String,Expr> cache=new HashMap<>();
    private final Random rng;
    private final long seed;
    private long operations;
    Map<String,Double> env=new HashMap<>();
    double x,y,z,u,v,t,wx,wy,wz;
    Formula(long seed,Random rng){this.seed=seed;this.rng=rng;}
    void clear(){wx=wy=wz=x=y=z=u=v=t=0;}
    double number(JsonElement el){
        check(el!=null&&el.isJsonPrimitive(),"Number or formula required");
        if(el.getAsJsonPrimitive().isNumber())return finite(el.getAsDouble());
        return finite(compile(el.getAsString()).eval());
    }
    Expr compile(String src){
        check(src.length()<=512,"Expression exceeds 512 characters");
        var expr=cache.get(src);
        if(expr==null){
            check(cache.size()<2048,"Too many expressions");
            var parser=new Parser(src);
            expr=parser.expression(0);
            parser.skip();
            check(parser.i==src.length(),"Unexpected text in "+src);
            cache.put(src,expr);
        }
        return expr;
    }
    private double finite(double n){check(Double.isFinite(n)&&abs(n)<=1.e12,"Invalid numeric result");return n;}
    private Expr cost(Expr inner){
        return ()->{check(++operations<=120000000L,"Expression budget exceeded");return finite(inner.eval());};
    }
    private double sample(long a,long b,long c){
        long n=seed^(a*0x9E3779B97F4A7C15L)^(b*0xBF58476D1CE4E5B9L)^(c*0x94D049BB133111EBL);
        n=(n^(n>>>30))*0xBF58476D1CE4E5B9L;
        n=(n^(n>>>27))*0x94D049BB133111EBL;
        return ((n^(n>>>31))>>>11)*0x1.0p-53;
    }
    // The remainder takes the divisor's sign, so a pattern continues across coordinate zero.
    private static double mod(double a,double b){
        double r=a%b;
        return r!=0&&(r<0)!=(b<0)?r+b:r;
    }
    private static double smooth(double n){return n*n*(3-2*n);}
    private double noise(double a,double b,double c){
        long x0=(long)floor(a),y0=(long)floor(b),z0=(long)floor(c);
        double dx=smooth(a-x0),dy=smooth(b-y0),dz=smooth(c-z0),n=0;
        for(int i=0;i<8;i++){
            int ix=i&1,iy=i>>1&1,iz=i>>2;
            n+=sample(x0+ix,y0+iy,z0+iz)*(ix==0?1-dx:dx)*(iy==0?1-dy:dy)*(iz==0?1-dz:dz);
        }
        return n;
    }
    Ground terrain;
    int ground(double x,double z){
        check(terrain!=null,"Provide terrain with radius");
        return terrain.at(x,z);
    }
    private double cellular(double x,double y,double z,boolean edge){
        long X=(long)floor(x),Y=(long)floor(y),Z=(long)floor(z);
        double first=Double.POSITIVE_INFINITY,second=first;
        for(int r=1;r<=2;r++){
            for(int i=-r;i<=r;i++)for(int j=-r;j<=r;j++)for(int k=-r;k<=r;k++){
                if(r==2&&max(abs(i),max(abs(j),abs(k)))<2)continue;
                long a=X+i,b=Y+j,c=Z+k;
                double dx=a-x+sample(a,b,c),dy=b-y+sample(a+3127,b,c),dz=c-z+sample(a,b+7171,c);
                double d=dx*dx+dy*dy+dz*dz;
                if(d<first){second=first;first=d;}else if(d<second)second=d;
            }
            check((operations+=r==1?27:98)<=120000000L,"Expression budget exceeded");
            if((edge?second:first)<=1)break;
        }
        return edge?sqrt(second)-sqrt(first):sqrt(first);
    }
    private static double union(double a,double b,double k){
        check(k>=0,"Negative blend");
        if(k==0)return min(a,b);
        double h=max(k-abs(a-b),0)/k;
        return min(a,b)-.25*k*h*h;
    }
    private static final Set<String> MASK_VARIABLES=Set.of("x","y","z","wx","wy","wz","seed","pi","tau");
    private Expr variable(String name){
        if(rng==null)check(MASK_VARIABLES.contains(name),"Unknown mask variable "+name);
        return switch(name){
            case "x"->()->x;case "y"->()->y;case "z"->()->z;
            case "u"->()->u;case "v"->()->v;case "t"->()->t;
            case "wx"->()->wx;case "wy"->()->wy;case "wz"->()->wz;case "seed"->()->seed;
            case "pi"->()->PI;case "tau"->()->2*PI;
            default->()->{
                var n=env.get(name);
                if(n==null)throw new IllegalArgumentException("Unknown variable "+name);
                return n;
            };
        };
    }
    private Expr fn(String name,List<Expr> args){
        if(rng==null)check(!name.equals("rand")&&!name.equals("ground"),"Use coordinate noise in masks");
        int n=switch(name){
            case "rand"->0;case "min","max","atan2","pow","hypot","ground"->2;
            case "sphere","warp"->4;case "torus"->5;case "box"->6;
            case "voronoi","edge","union","intersect","subtract"->3;
            case "noise","fbm","clamp","mix","if","smoothstep","length"->3;default->1;
        };
        check(n==args.size(),"Wrong arity for "+name);
        Expr a=n>=1?args.get(0):null,b=n>=2?args.get(1):null,c=n>=3?args.get(2):null;
        return switch(name){
            case "ground"->()->ground(a.eval(),b.eval());
            case "union"->()->union(a.eval(),b.eval(),c.eval());
            case "intersect"->()->-union(-a.eval(),-b.eval(),c.eval());
            case "subtract"->()->-union(-a.eval(),b.eval(),c.eval());
            case "sphere"->()->hypot(hypot(a.eval(),b.eval()),c.eval())-args.get(3).eval();
            case "torus"->()->{
                double x=a.eval(),y=b.eval(),z=c.eval();
                return hypot(hypot(x,z)-args.get(3).eval(),y)-args.get(4).eval();
            };
            case "box"->()->{
                double x=abs(a.eval())-args.get(3).eval(),y=abs(b.eval())-args.get(4).eval(),z=abs(c.eval())-args.get(5).eval();
                return hypot(hypot(max(x,0),max(y,0)),max(z,0))+min(0,max(x,max(y,z)));
            };
            case "voronoi","edge"->()->cellular(a.eval(),b.eval(),c.eval(),name.equals("edge"));
            case "warp"->()->{
                double x=a.eval(),y=b.eval(),z=c.eval(),m=args.get(3).eval();
                check((operations+=16)<=120000000L,"Expression budget exceeded");
                return noise(x+m*(noise(x+11,y,z)-.5),y+m*(noise(x,y+23,z)-.5),z+m*(noise(x,y,z+47)-.5));
            };
            case "rand"->rng::nextDouble;
            case "sin"->()->sin(a.eval());case "cos"->()->cos(a.eval());case "tan"->()->tan(a.eval());
            case "abs"->()->abs(a.eval());case "sqrt"->()->sqrt(a.eval());
            case "ceil"->()->ceil(a.eval());case "floor"->()->floor(a.eval());case "round"->()->round(a.eval());
            case "min"->()->min(a.eval(),b.eval());case "max"->()->max(a.eval(),b.eval());
            case "atan2"->()->atan2(a.eval(),b.eval());case "pow"->()->pow(a.eval(),b.eval());
            case "hypot"->()->hypot(a.eval(),b.eval());case "noise"->()->noise(a.eval(),b.eval(),c.eval());
            case "fbm"->()->{
                double px=a.eval(),py=b.eval(),pz=c.eval();
                check((operations+=24)<=120000000L,"Expression budget exceeded");
                double sum=0;
                for(int j=1;j<=16;j*=2)sum+=noise(j*px,j*py,j*pz)/j;
                return sum*(16./31);
            };
            case "length"->()->hypot(hypot(a.eval(),b.eval()),c.eval());
            case "smoothstep"->()->{
                double low=a.eval(),high=b.eval();
                check(low<high,"smoothstep needs increasing edges");
                return smooth(clamp((c.eval()-low)/(high-low),0.,1.));
            };
            case "clamp"->()->clamp(a.eval(),b.eval(),c.eval());
            case "mix"->()->{double l=a.eval();return l+(b.eval()-l)*c.eval();};
            case "if"->()->a.eval()!=0?b.eval():c.eval();
            default->throw new IllegalArgumentException("Unknown function "+name);
        };
    }
    private static final String[] OPS={"||","&&","==","!=","<=",">=","<",">","+","-","*","/","%","^"};
    private static final int[] PREC={1,2,3,3,4,4,4,4,5,5,6,6,6,7};
    private final class Parser {
        final String src;
        int i,depth,tokens;
        Parser(String src){this.src=src;}
        void skip(){while(i<src.length()&&Character.isWhitespace(src.charAt(i)))i++;}
        boolean eat(String token){
            skip();
            if(!src.startsWith(token,i))return false;
            i+=token.length();return true;
        }
        Expr expression(int min){
            check(++depth<=40&&++tokens<=160,"Formula too complex");
            Expr left=cost(atom());
            while(true){
                skip();
                int op=0;
                while(op<OPS.length&&!src.startsWith(OPS[op],i))op++;
                if(op==OPS.length||PREC[op]<min)break;
                i+=OPS[op].length();
                Expr a=left,b=expression(PREC[op]+(op==13?0:1));
                left=cost(switch(OPS[op]){
                    case "+"->()->a.eval()+b.eval();case "-"->()->a.eval()-b.eval();
                    case "*"->()->a.eval()*b.eval();case "/"->()->a.eval()/b.eval();
                    case "%"->()->mod(a.eval(),b.eval());case "^"->()->pow(a.eval(),b.eval());
                    case "<"->()->a.eval()<b.eval()?1:0;case ">"->()->a.eval()>b.eval()?1:0;
                    case "<="->()->a.eval()<=b.eval()?1:0;case ">="->()->a.eval()>=b.eval()?1:0;
                    case "=="->()->a.eval()==b.eval()?1:0;case "!="->()->a.eval()!=b.eval()?1:0;
                    case "&&"->()->a.eval()!=0&&b.eval()!=0?1:0;case "||"->()->a.eval()!=0||b.eval()!=0?1:0;
                    default->throw new IllegalArgumentException("Operator");
                });
            }
            depth--;return left;
        }
        Expr atom(){
            if(eat("-")){var a=expression(7);return ()->-a.eval();}
            if(eat("+"))return expression(7);
            if(eat("(")){Expr e=expression(0);check(eat(")"),"Missing )");return e;}
            skip();int a=i;
            check(i<src.length(),"Incomplete expression");
            char c=src.charAt(i);
            if(Character.isDigit(c)||c=='.'){
                while(i<src.length()&&(Character.isDigit(src.charAt(i))||src.charAt(i)=='.'))i++;
                double d=finite(Double.parseDouble(src.substring(a,i)));return ()->d;
            }
            while(i<src.length()&&(Character.isLetterOrDigit(src.charAt(i))||src.charAt(i)=='_'))i++;
            check(i>a,"Unknown expression token");
            String name=src.substring(a,i);
            if(!eat("("))return variable(name);
            var args=new ArrayList<Expr>();
            if(!eat(")")){
                do{args.add(expression(0));}while(eat(","));
                check(eat(")"),"Missing function )");
            }
            return fn(name,args);
        }
    }
}
