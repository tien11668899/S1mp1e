/* glslcheck — compile and link GLSL programs with the installed OpenGL driver, as a game would.
 * usage: glslcheck.exe <list file>   (one program per line: label|vertex file|fragment file)
 * A hidden window gets a legacy (compatibility profile) context; nothing is shown on screen.
 * Exit code: 0 when every program compiled and linked. */
#include <windows.h>
#include <GL/gl.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

typedef char GLchar;
#define GL_FRAGMENT_SHADER 0x8B30
#define GL_VERTEX_SHADER 0x8B31
#define GL_COMPILE_STATUS 0x8B81
#define GL_LINK_STATUS 0x8B82
#define GL_INFO_LOG_LENGTH 0x8B84
#define GL_SHADING_LANGUAGE_VERSION 0x8B8C

typedef GLuint (APIENTRY *PFN_CreateShader)(GLenum);
typedef void (APIENTRY *PFN_ShaderSource)(GLuint, GLsizei, const GLchar *const *, const GLint *);
typedef void (APIENTRY *PFN_CompileShader)(GLuint);
typedef void (APIENTRY *PFN_GetShaderiv)(GLuint, GLenum, GLint *);
typedef void (APIENTRY *PFN_GetShaderInfoLog)(GLuint, GLsizei, GLsizei *, GLchar *);
typedef GLuint (APIENTRY *PFN_CreateProgram)(void);
typedef void (APIENTRY *PFN_AttachShader)(GLuint, GLuint);
typedef void (APIENTRY *PFN_LinkProgram)(GLuint);
typedef void (APIENTRY *PFN_GetProgramiv)(GLuint, GLenum, GLint *);
typedef void (APIENTRY *PFN_GetProgramInfoLog)(GLuint, GLsizei, GLsizei *, GLchar *);
typedef void (APIENTRY *PFN_DeleteShader)(GLuint);
typedef void (APIENTRY *PFN_DeleteProgram)(GLuint);

static PFN_CreateShader pCreateShader;
static PFN_ShaderSource pShaderSource;
static PFN_CompileShader pCompileShader;
static PFN_GetShaderiv pGetShaderiv;
static PFN_GetShaderInfoLog pGetShaderInfoLog;
static PFN_CreateProgram pCreateProgram;
static PFN_AttachShader pAttachShader;
static PFN_LinkProgram pLinkProgram;
static PFN_GetProgramiv pGetProgramiv;
static PFN_GetProgramInfoLog pGetProgramInfoLog;
static PFN_DeleteShader pDeleteShader;
static PFN_DeleteProgram pDeleteProgram;

static void *load(const char *name) {
    void *p = (void *)wglGetProcAddress(name);
    if (!p || p == (void *)1 || p == (void *)2 || p == (void *)3 || p == (void *)-1) {
        fprintf(stderr, "missing GL function %s\n", name);
        exit(3);
    }
    return p;
}

static char *readAll(const char *path) {
    FILE *f = fopen(path, "rb");
    if (!f) { fprintf(stderr, "cannot read %s\n", path); exit(3); }
    fseek(f, 0, SEEK_END);
    long n = ftell(f);
    fseek(f, 0, SEEK_SET);
    char *s = (char *)malloc(n + 1);
    size_t got = fread(s, 1, n, f);
    s[got] = 0;
    fclose(f);
    return s;
}

static int compile(GLuint *out, GLenum type, const char *path, const char *label) {
    char *src = readAll(path);
    GLuint s = pCreateShader(type);
    const GLchar *srcs[1] = { src };
    pShaderSource(s, 1, srcs, NULL);
    pCompileShader(s);
    GLint ok = 0, len = 0;
    pGetShaderiv(s, GL_COMPILE_STATUS, &ok);
    pGetShaderiv(s, GL_INFO_LOG_LENGTH, &len);
    if (len > 1) {
        char *log = (char *)malloc(len + 1);
        pGetShaderInfoLog(s, len, NULL, log);
        printf("[%s %s] %s (%s)\n%s\n", label, type == GL_VERTEX_SHADER ? "vsh" : "fsh",
               ok ? "warnings" : "ERRORS", path, log);
        free(log);
    }
    free(src);
    *out = s;
    return ok;
}

int main(int argc, char **argv) {
    if (argc != 2) { fprintf(stderr, "usage: glslcheck <list file>\n"); return 3; }
    HINSTANCE inst = GetModuleHandleA(NULL);
    WNDCLASSA wc;
    memset(&wc, 0, sizeof(wc));
    wc.style = CS_OWNDC;
    wc.lpfnWndProc = DefWindowProcA;
    wc.hInstance = inst;
    wc.lpszClassName = "glslcheck";
    RegisterClassA(&wc);
    HWND hwnd = CreateWindowA("glslcheck", "glslcheck", WS_POPUP, 0, 0, 8, 8, NULL, NULL, inst, NULL);
    HDC dc = GetDC(hwnd);
    PIXELFORMATDESCRIPTOR pfd;
    memset(&pfd, 0, sizeof(pfd));
    pfd.nSize = sizeof(pfd);
    pfd.nVersion = 1;
    pfd.dwFlags = PFD_DRAW_TO_WINDOW | PFD_SUPPORT_OPENGL | PFD_DOUBLEBUFFER;
    pfd.iPixelType = PFD_TYPE_RGBA;
    pfd.cColorBits = 32;
    pfd.cDepthBits = 24;
    SetPixelFormat(dc, ChoosePixelFormat(dc, &pfd), &pfd);
    HGLRC rc = wglCreateContext(dc);
    if (!rc || !wglMakeCurrent(dc, rc)) { fprintf(stderr, "no OpenGL context\n"); return 3; }
    printf("GL %s | GLSL %s | %s\n", (const char *)glGetString(GL_VERSION),
           (const char *)glGetString(GL_SHADING_LANGUAGE_VERSION), (const char *)glGetString(GL_RENDERER));

    pCreateShader = (PFN_CreateShader)load("glCreateShader");
    pShaderSource = (PFN_ShaderSource)load("glShaderSource");
    pCompileShader = (PFN_CompileShader)load("glCompileShader");
    pGetShaderiv = (PFN_GetShaderiv)load("glGetShaderiv");
    pGetShaderInfoLog = (PFN_GetShaderInfoLog)load("glGetShaderInfoLog");
    pCreateProgram = (PFN_CreateProgram)load("glCreateProgram");
    pAttachShader = (PFN_AttachShader)load("glAttachShader");
    pLinkProgram = (PFN_LinkProgram)load("glLinkProgram");
    pGetProgramiv = (PFN_GetProgramiv)load("glGetProgramiv");
    pGetProgramInfoLog = (PFN_GetProgramInfoLog)load("glGetProgramInfoLog");
    pDeleteShader = (PFN_DeleteShader)load("glDeleteShader");
    pDeleteProgram = (PFN_DeleteProgram)load("glDeleteProgram");

    FILE *list = fopen(argv[1], "rb");
    if (!list) { fprintf(stderr, "cannot read %s\n", argv[1]); return 3; }
    char line[4096];
    int total = 0, failed = 0;
    while (fgets(line, sizeof(line), list)) {
        line[strcspn(line, "\r\n")] = 0;
        if (!line[0]) continue;
        char *label = strtok(line, "|");
        char *vpath = strtok(NULL, "|");
        char *fpath = strtok(NULL, "|");
        if (!label || !vpath || !fpath) continue;
        total++;
        GLuint vs, fs;
        int okV = compile(&vs, GL_VERTEX_SHADER, vpath, label);
        int okF = compile(&fs, GL_FRAGMENT_SHADER, fpath, label);
        if (okV && okF) {
            GLuint p = pCreateProgram();
            pAttachShader(p, vs);
            pAttachShader(p, fs);
            pLinkProgram(p);
            GLint ok = 0, len = 0;
            pGetProgramiv(p, GL_LINK_STATUS, &ok);
            pGetProgramiv(p, GL_INFO_LOG_LENGTH, &len);
            if (len > 1) {
                char *log = (char *)malloc(len + 1);
                pGetProgramInfoLog(p, len, NULL, log);
                printf("[%s link] %s\n%s\n", label, ok ? "warnings" : "ERRORS", log);
                free(log);
            }
            if (!ok) failed++;
            pDeleteProgram(p);
        } else {
            failed++;
        }
        pDeleteShader(vs);
        pDeleteShader(fs);
    }
    fclose(list);
    printf("%d of %d programs failed\n", failed, total);
    wglMakeCurrent(NULL, NULL);
    wglDeleteContext(rc);
    ReleaseDC(hwnd, dc);
    DestroyWindow(hwnd);
    return failed ? 1 : 0;
}
