/*

This file is part of the Fuzion language implementation.

The Fuzion language implementation is free software: you can redistribute it
and/or modify it under the terms of the GNU General Public License as published
by the Free Software Foundation, version 3 of the License.

The Fuzion language implementation is distributed in the hope that it will be
useful, but WITHOUT ANY WARRANTY; without even the implied warranty of
MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU General Public
License for more details.

You should have received a copy of the GNU General Public License along with The
Fuzion language implementation.  If not, see <https://www.gnu.org/licenses/>.

*/

/*-----------------------------------------------------------------------
 *
 * Tokiwa Software GmbH, Germany
 *
 * Source of windows code of Fuzion C backend.
 *
 *---------------------------------------------------------------------*/

// "For example if you want to use winsock2.h you better make sure
// WIN32_LEAN_AND_MEAN is always defined because otherwise you will
// get conflicting declarations between the WinSock versions."
// https://stackoverflow.com/questions/11040133/what-does-defining-win32-lean-and-mean-exclude-exactly#comment108482188_11040230
#define WIN32_LEAN_AND_MEAN

#define GC_DONT_INCLUDE_WINDOWS_H
#include <gc.h>

#include <stdio.h>
#include <stdlib.h>
#include <errno.h>
#include <stdint.h>
#include <stdbool.h>
#include <string.h>
#include <assert.h>
#include <time.h>
#include <math.h>

#include <winsock2.h>
#include <windows.h>
#include <ws2tcpip.h>
#include <winbase.h>
#include <process.h>
#include <synchapi.h> // WaitForSingleObject
#include <namedpipeapi.h>
#include <direct.h>

#include "fz.h"

static_assert(sizeof(L'\0') == 2, "wide char, unexpected bytes");
static_assert(_WIN32_WINNT >= 0x0600, "rt: win, expected Windows Vista or greater.");


/**
 * convert utf-8 string to wide string
 * NOTE: caller is responsible for freeing the memory
 */
wchar_t* utf8_to_wide_str(const char* str)
{
  int wideCharLen = MultiByteToWideChar(CP_UTF8, 0, str, -1, NULL, 0);
  assert(wideCharLen != 0);
  wchar_t* wideStr = (wchar_t*)malloc(wideCharLen * sizeof(wchar_t));
  MultiByteToWideChar(CP_UTF8, 0, str, -1, wideStr, wideCharLen);
  return wideStr;
}

// zero memory
void fzE_mem_zero_secure(void *dest, size_t sz)
{
  SecureZeroMemory(dest, sz);
}

// returns the latest error number of
// the current thread
int64_t fzE_last_error(void){
  return GetLastError();
}

// make directory, return zero on success
int fzE_mkdir(const char *pathname){
  wchar_t* wideStr = utf8_to_wide_str(pathname);
  int result = CreateDirectoryW(wideStr, NULL)
    ? 0
    : -1;
  free(wideStr);
  return result;
}


typedef struct {
    HANDLE handle;
    WIN32_FIND_DATAW findData;
} fzE_dir_struct;

void * fzE_opendir(const char *pathname, int64_t * result) {
  fzE_dir_struct *dir = (fzE_dir_struct *)fzE_malloc_safe(sizeof(fzE_dir_struct));

  /* NYI: UNDER DEVELOPMENT:
  int len = strlen(pathname) + strlen("\\\\?\\\\*") + 1;
  char searchPath[len];
  // By default, the name is limited to MAX_PATH characters.
  // To extend this limit to 32,767 wide characters, prepend "\\?\" to the path.
  // https://learn.microsoft.com/en-us/windows/win32/api/fileapi/nf-fileapi-findfirstfilea
  snprintf(searchPath, len, "\\\\?\\%s\\*", pathname);
 */

  char searchPath[MAX_PATH];
  snprintf(searchPath, MAX_PATH, "%s\\*", pathname);

  wchar_t* wideStr = utf8_to_wide_str(searchPath);
  dir->handle = FindFirstFileW(wideStr, &dir->findData);
  free(wideStr);

  if (dir->handle == INVALID_HANDLE_VALUE) {
    fzE_free(dir);
    result[0] = GetLastError();
    return NULL;
  } else {
    result[0] = 0;
    return dir;
  }
}

int fzE_dir_read(intptr_t * dir, int8_t * result) {
  fzE_dir_struct *d = (fzE_dir_struct *)dir;
  BOOL res = FALSE;
  while ((res = FindNextFileW(d->handle, &d->findData)) &&
        // skip dot and dot-dot paths.
        (wcscmp(d->findData.cFileName, L".") == 0 || wcscmp(d->findData.cFileName, L"..") == 0));

  if (!res) {
    return GetLastError() == ERROR_NO_MORE_FILES ? 0 : -1;
  }
  else {
    int sizeNeeded = WideCharToMultiByte(CP_UTF8, 0, d->findData.cFileName, -1, NULL, 0, NULL, NULL);
    assert (sizeNeeded != 0);
    assert(sizeNeeded >= 0 && sizeNeeded<1024); // NYI:

    int len = WideCharToMultiByte(CP_UTF8, 0, d->findData.cFileName, -1, (void *)result, sizeNeeded, NULL, NULL) - 1;

    return len == 0
      ? -1
      : len;
  }
}

int fzE_dir_close(intptr_t * dir) {
  fzE_dir_struct *d = (fzE_dir_struct *)dir;
  BOOL res = FindClose(d->handle);
  fzE_free(dir);

  return res
    ? 0
    : -1;
}



// 0 = blocking
// 1 = none_blocking
int fzE_set_blocking(int sockfd, int blocking)
{
  u_long b = blocking;
  return ioctlsocket(sockfd, FIONBIO, &b);
}


// helper function to retrieve
// the last error that occurred.
int fzE_net_error(void)
{
  return WSAGetLastError();
}


// fuzion family number -> system family number
int fzE_get_family(int family)
{
  return family == 1
    ? AF_UNIX
    : family == 2
    ? AF_INET
    : family == 10
    ? AF_INET6
    : -1;
}


// fuzion socket type number -> system socket type number
int fzE_get_socket_type(int socktype)
{
  return socktype == 1
    ? SOCK_STREAM
    : socktype == 2
    ? SOCK_DGRAM
    : socktype == 3
    ? SOCK_RAW
    : -1;
}


// fuzion protocol number -> system protocol number
int fzE_get_protocol(int protocol)
{
  return protocol == 6
    ? IPPROTO_TCP
    : protocol == 17
    ? IPPROTO_UDP
    : protocol == 0
    ? IPPROTO_IP
    : protocol == 41
    ? IPPROTO_IPV6
    : -1;
}


// close a socket descriptor
int fzE_socket_close(int sockfd)
{
  closesocket(sockfd);
  return fzE_net_error();
}


// initialize a new socket for given
// family, socket_type, protocol
int fzE_socket(int family, int type, int protocol){
  return socket(fzE_get_family(family), fzE_get_socket_type(type), fzE_get_protocol(protocol));
}


// get addrinfo structure used for binding/connection of a socket.
int fzE_getaddrinfo(int family, int socktype, int protocol, int flags, char * host, char * port, struct addrinfo ** result){
  struct addrinfo hints;

  ZeroMemory(&hints, sizeof(hints));

  hints.ai_family = fzE_get_family(family);
  hints.ai_socktype = fzE_get_socket_type(socktype);
  hints.ai_protocol = fzE_get_protocol(protocol);
  hints.ai_flags = flags;

  return getaddrinfo(host, port, &hints, result);
}


// create a new socket and bind to given host:port
// -1 error, 0 success
int fzE_bind(int sockfd, int family, int socktype, int protocol, char * host, char * port){
  struct addrinfo *addr_info = NULL;
  int addrRes = fzE_getaddrinfo(family, socktype, protocol, AI_PASSIVE, host, port, &addr_info);
  if (addrRes != 0)
  {
    SetLastError(fzE_net_error());
    return -1;
  }
  int bind_res = bind(sockfd, addr_info->ai_addr, (int)addr_info->ai_addrlen);
  if (bind_res != 0)
    {
      SetLastError(fzE_net_error());
    }
  freeaddrinfo(addr_info);
  return bind_res;
}


// set the given socket to listening
// backlog = queuelength of pending connections
int fzE_listen(int sockfd, int backlog){
  return ( listen(sockfd, backlog) == -1 )
    ? fzE_net_error()
    : 0;
}


// accept a new connection
// blocks if socket is blocking
int fzE_accept(int sockfd){
  return accept(sockfd, NULL, NULL);
}


// create connection for given parameters
// -1 error, 0 success
int fzE_connect(int sockfd, int family, int socktype, int protocol, char * host, char * port){
  struct addrinfo *addr_info = NULL;
  int addrRes = fzE_getaddrinfo(family, socktype, protocol, 0, host, port, &addr_info);
  if (addrRes != 0)
  {
    SetLastError(fzE_net_error());
    return -1;
  }
  int con_res = connect(sockfd, addr_info->ai_addr, addr_info->ai_addrlen);
  if (con_res != 0)
    {
      SetLastError(fzE_net_error());
    }
  freeaddrinfo(addr_info);
  return con_res;
}


// get the peer's ip address
// result is the length of the ip address written to buf
// might return useless information when called on udp socket
int fzE_get_peer_address(int sockfd, void * buf) {
  struct sockaddr_storage peeraddr;
  socklen_t peeraddrlen = sizeof(peeraddr);
  int result = -1;
  if (getpeername(sockfd, (struct sockaddr *)&peeraddr, &peeraddrlen) != -1)
    {
      if (peeraddr.ss_family == AF_INET)
        {
          fzE_memcpy(buf, &(((struct sockaddr_in *)&peeraddr)->sin_addr.s_addr), 4);
          result = 4;
        }
      else if (peeraddr.ss_family == AF_INET6)
        {
          fzE_memcpy(buf, &(((struct sockaddr_in6 *)&peeraddr)->sin6_addr.s6_addr), 16);
          result = 16;
        }
    }
  return result;
}


// get the peer's port
// result is the port number
// might return useless information when called on udp socket
unsigned short fzE_get_peer_port(int sockfd) {
  struct sockaddr_storage peeraddr;
  socklen_t peeraddrlen = sizeof(peeraddr);
  if (getpeername(sockfd, (struct sockaddr *)&peeraddr, &peeraddrlen) == -1) {
    return 0;
  } else if (peeraddr.ss_family == AF_INET) {
    return ntohs(((struct sockaddr_in *)&peeraddr)->sin_port);
  } else if (peeraddr.ss_family == AF_INET6) {
    return ntohs(((struct sockaddr_in6 *)&peeraddr)->sin6_port);
  } else {
    return 0;
  }
}


// read up to count bytes bytes from sockfd
// into buf. may block if socket is  set to blocking.
// return -1 on error or number of bytes read
int fzE_socket_read(int sockfd, void * buf, size_t count){
  int rec_res = recvfrom( sockfd, buf, count, 0, NULL, NULL );
  if (rec_res == -1)
  {
    // silently discard rest to
    // match behaviour on linux
    return fzE_net_error() == WSAEMSGSIZE
      ? (int) count
      : rec_res;
  }
  return rec_res;
}


// write buf to sockfd
// may block if socket is set to blocking.
// -1 or number of bytes written on success
int fzE_socket_write(int sockfd, const void * buf, size_t count){
  // NYI: setlast error missing: fzE_net_error
  return sendto( sockfd, buf, count, 0, NULL, 0 );
}


// for 64-bit offset returns the 32 highest bits as a DWORD
DWORD high_word(off_t value) {
  return sizeof(off_t) == 4
    ? 0
    : (DWORD)(value >> 32);
}


// for 64-bit offset returns the 32 lowest bits as a DWORD
DWORD low_word(off_t value) {
  return (DWORD)(value & ((1ULL << 32) - 1));
}


// returns -1 on error, size of file in bytes otherwise
long fzE_get_file_size(void * file) {
  LARGE_INTEGER size;
  if (!GetFileSizeEx((HANDLE)file, &size) || size.QuadPart > LONG_MAX) {
      return -1;
  }
  return (long)size.QuadPart;
}


/*
 * create a memory map of a file at an offset.
 * unix:    the offset must be a multiple of the page size, usually 4096 bytes.
 * windows: the offset must be a multiple of the memory allocation granularity, usually 65536 bytes
 *          see also, https://devblogs.microsoft.com/oldnewthing/20031008-00/?p=42223
 *
 * returns:
 *   - error   :  NULL
 *   - success :  an address where the file was mapped to
 */
void * fzE_mmap(void * file, uint64_t offset, size_t size) {

  if ((unsigned long)fzE_get_file_size(file) < (offset + size)){
    return NULL;
  }

  /* "If dwMaximumSizeLow and dwMaximumSizeHigh are 0 (zero), the maximum size of the file mapping
      object is equal to the current size of the file that hFile identifies.
      An attempt to map a file with a length of 0 (zero) fails with an error code
      of ERROR_FILE_INVALID. Applications should test for files with a length of 0 (zero) and reject those files."
  */
  HANDLE file_mapping_handle = CreateFileMapping(file, NULL, PAGE_READWRITE, 0, 0, NULL);
  if (file_mapping_handle == NULL) {
    return NULL;
  }

  void * mapped_address = MapViewOfFile(file_mapping_handle, FILE_MAP_ALL_ACCESS, high_word(offset), low_word(offset), size);

  CloseHandle(file_mapping_handle);

  return mapped_address;
}


// unmap an address that was previously mapped by fzE_mmap
// -1 error, 0 success
int fzE_munmap(void * mapped_address, const int file_size){
  return UnmapViewOfFile(mapped_address)
    ? 0
    : -1;
}


/**
 * @return the time of the given posix clock
 */
uint64_t fzE_posix_time(int clockid)
{
  // NYI: BUG: clockid currently ignored
  static LARGE_INTEGER frequency = {0};
  if (frequency.QuadPart == 0) {
      if (!QueryPerformanceFrequency(&frequency)) {
          fprintf(stderr, "*** QueryPerformanceFrequency failed\n");
          exit(EXIT_FAILURE);
      }
  }

  LARGE_INTEGER counter;
  if (!QueryPerformanceCounter(&counter)) {
      fprintf(stderr, "*** QueryPerformanceCounter failed\n");
      exit(EXIT_FAILURE);
  }

  // assert that this division will not be rounded to zero
  assert( 1000000000ULL / frequency.QuadPart != 0ULL );

  return (uint64_t)(counter.QuadPart * (1000000000ULL / frequency.QuadPart));
}


/**
 * Sleep for `n` nano seconds.
 */
void fzE_nanosleep(uint64_t n)
{
  uint64_t start = fzE_posix_time(-1);
  uint64_t end = start + n;

  uint64_t now = fzE_posix_time(-1);
  while (now < end)
    {
      uint64_t remaining_ms = (end - now) / 1000000ULL;
      Sleep((DWORD)(remaining_ms == 0 ? 1ULL : remaining_ms));
      now = fzE_posix_time(-1);
    }
}


/**
 * remove a file or path
 */
int fzE_rm(char * path)
{
  int result = -1;

  wchar_t* wideStr = utf8_to_wide_str(path);

  if (DeleteFileW(wideStr)) {
    result = 0;
  }
  else if (RemoveDirectoryW(wideStr)) {
    result = 0;
  }

  free(wideStr);

  return result;
}


/**
 * convert from windows file time to unix time stamp
 * see also: https://learn.microsoft.com/en-us/windows/win32/sysinfo/file-times
 */
int64_t win_time_to_unix_time(LONGLONG qp)
{
  static const int64_t WINDOWS_TO_UNIX_EPOCH_DIFF = 11644473600ULL;
  return (qp / 10000000ULL) - WINDOWS_TO_UNIX_EPOCH_DIFF;
}


/**
 * Get file status (resolves symbolic links)
 */
int fzE_stat(const char *pathname, int64_t * metadata)
{
  int result = -1;

  WIN32_FILE_ATTRIBUTE_DATA fileInfo;

  wchar_t* wideStr = utf8_to_wide_str(pathname);

  if (GetFileAttributesExW(wideStr, GetFileExInfoStandard, &fileInfo)) {
    LARGE_INTEGER fileSize;
    fileSize.HighPart = fileInfo.nFileSizeHigh;
    fileSize.LowPart = fileInfo.nFileSizeLow;

    ULARGE_INTEGER lat;
    lat.LowPart =  fileInfo.ftLastAccessTime.dwLowDateTime;
    lat.HighPart = fileInfo.ftLastAccessTime.dwHighDateTime;

    ULARGE_INTEGER lwt;
    lwt.LowPart =  fileInfo.ftLastWriteTime.dwLowDateTime;
    lwt.HighPart = fileInfo.ftLastWriteTime.dwHighDateTime;

    ULARGE_INTEGER ct;
    ct.LowPart =  fileInfo.ftCreationTime.dwLowDateTime;
    ct.HighPart = fileInfo.ftCreationTime.dwHighDateTime;

    metadata[0] = fileSize.QuadPart;
    metadata[1] = win_time_to_unix_time(lat.QuadPart); /* Time of last access */
    metadata[2] = win_time_to_unix_time(lwt.QuadPart); /* Time of last modification */
    metadata[3] = win_time_to_unix_time(ct.QuadPart);  /* Time of last status change */
    metadata[4] = (fileInfo.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) ? 0 : 1;
    metadata[5] = (fileInfo.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) ? 1 : 0;
    metadata[6] = 0; /* NYI: UNDER DEVELOPMENT: is link  */
    metadata[7] = 0; /* NYI: UNDER DEVELOPMENT: uid  */
    metadata[8] = 0; /* NYI: UNDER DEVELOPMENT: gid  */

    result = 0;
  }
  else {
    metadata[0] = (int64_t)GetLastError();
    metadata[1] = 0LL;
    metadata[2] = 0LL;
    metadata[3] = 0LL;
    result = -1;
  }

  free(wideStr);

  return result;
}


/**
 * Get file status (does not resolve symbolic links)
 */
int fzE_lstat(const char *pathname, int64_t * metadata)
{
  int result = -1;

  BY_HANDLE_FILE_INFORMATION fileInfo;

  SECURITY_ATTRIBUTES sa = {0};
  sa.nLength = sizeof(SECURITY_ATTRIBUTES);
  sa.bInheritHandle = FALSE;
  sa.lpSecurityDescriptor = NULL;

  wchar_t* wideStr = utf8_to_wide_str(pathname);

  HANDLE hFile = CreateFileW(
      wideStr,
      GENERIC_READ,
      FILE_SHARE_READ,
      &sa,
      OPEN_EXISTING,
      FILE_ATTRIBUTE_NORMAL | FILE_FLAG_OPEN_REPARSE_POINT | FILE_FLAG_BACKUP_SEMANTICS,
      NULL
  );

  free(wideStr);

  if (hFile != INVALID_HANDLE_VALUE && GetFileInformationByHandle(hFile, &fileInfo)) {
    LARGE_INTEGER fileSize;
    fileSize.HighPart = fileInfo.nFileSizeHigh;
    fileSize.LowPart = fileInfo.nFileSizeLow;

    ULARGE_INTEGER lat;
    lat.LowPart =  fileInfo.ftLastAccessTime.dwLowDateTime;
    lat.HighPart = fileInfo.ftLastAccessTime.dwHighDateTime;

    ULARGE_INTEGER lwt;
    lwt.LowPart =  fileInfo.ftLastWriteTime.dwLowDateTime;
    lwt.HighPart = fileInfo.ftLastWriteTime.dwHighDateTime;

    ULARGE_INTEGER ct;
    ct.LowPart =  fileInfo.ftCreationTime.dwLowDateTime;
    ct.HighPart = fileInfo.ftCreationTime.dwHighDateTime;

    metadata[0] = fileSize.QuadPart;
    metadata[1] = win_time_to_unix_time(lat.QuadPart); /* Time of last access */
    metadata[2] = win_time_to_unix_time(lwt.QuadPart); /* Time of last modification */
    metadata[3] = win_time_to_unix_time(ct.QuadPart);  /* Time of last status change */
    metadata[4] = (fileInfo.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) ? 0 : 1;
    metadata[5] = (fileInfo.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) ? 1 : 0;
    metadata[6] = 0; /* NYI: UNDER DEVELOPMENT: is link  */
    metadata[7] = 0; /* NYI: UNDER DEVELOPMENT: uid  */
    metadata[8] = 0; /* NYI: UNDER DEVELOPMENT: gid  */

    CloseHandle(hFile);

    result = 0;
  }
  else {
    metadata[0] = (int64_t)GetLastError();
    metadata[1] = 0LL;
    metadata[2] = 0LL;
    metadata[3] = 0LL;
    result = -1;
  }


  return result;
}

CRITICAL_SECTION fzE_global_mutex;

/**
 * Run platform-specific initialisation code
 */
void fzE_init(void)
{
  // NYI: UNDER DEVELOPMENT: what about none UTF8 terminals?
  // set console output code page to UTF-8
  SetConsoleOutputCP(CP_UTF8);
  // also set input code page
  SetConsoleCP(CP_UTF8);

  // Initialize Winsock
  WSADATA wsaData;
  if (WSAStartup(MAKEWORD(2,2), &wsaData) != 0) {
    fprintf(stderr, "*** WSAStartup failed\n");
    exit(EXIT_FAILURE);
  }
  // NYI: UNDER DEVELOPMENT: WSACleanup

  if (!InitializeCriticalSectionEx(&fzE_global_mutex, 0, 0))
  {
    fprintf(stderr, "*** InitializeCriticalSectionEx failed\n");
    exit(EXIT_FAILURE);
  }
  // NYI: UNDER DEVELOPMENT: DeleteCriticalSection(&fzE_global_mutex);

  GC_INIT();
}

typedef void* (*posix_thread_func)(void*);
typedef struct {
  posix_thread_func func;
  void* arg;
  HANDLE handle;   // handle of the new thread, set before it is resumed
} thread_trampoline_t;


/*
 * Real handle of the current thread, NULL if not known yet.
 *
 * For threads started by fzE_thread_create, this is the handle returned by
 * fzE_thread_create.  Otherwise, it is created lazily by fzE_thread_current.
 *
 * Only this variable is thread local; the handle itself is valid in all
 * threads of the process until it is closed by fzE_thread_join.
 */
static _Thread_local HANDLE fzE_current_thread_handle = NULL;


unsigned int __stdcall trampoline_wrapper(void* raw_arg) {
  thread_trampoline_t* trampoline = (thread_trampoline_t*)raw_arg;
  fzE_current_thread_handle = trampoline->handle;
  trampoline->func(trampoline->arg);
  // NYI: free: trampoline
  return 0;
}


/**
 * Get pointer to current thread.
 */
void * fzE_thread_current(void)
{
  if (fzE_current_thread_handle == NULL)
    {
      // GetCurrentThread() returns a pseudo handle that always refers to the
      // thread that uses it, so it cannot be used by other threads.  Create
      // a real handle instead.  This happens only for threads that were not
      // started by fzE_thread_create, i.e., the main thread.  The handle is
      // never closed.
      HANDLE p = GetCurrentProcess();
      if (!DuplicateHandle(p, GetCurrentThread(), p, &fzE_current_thread_handle,
                           0, FALSE, DUPLICATE_SAME_ACCESS))
        {
          fprintf(stderr, "*** DuplicateHandle failed with error %lu\n", GetLastError());
          exit(EXIT_FAILURE);
        }
    }
  return fzE_current_thread_handle;
}


/**
 * Start a new thread, returns a pointer to the thread.
 */
void * fzE_thread_create(void *(*code)(void *),
                          void *restrict args)
{
  thread_trampoline_t* trampoline = (thread_trampoline_t*)fzE_malloc_safe(sizeof(thread_trampoline_t));
  trampoline->func = code;
  trampoline->arg = args;
  HANDLE handle = (HANDLE)GC_beginthreadex(
    NULL,                // security attributes
    0,                   // stack size
    trampoline_wrapper,  // thread function
    trampoline,          // argument to thread function
    CREATE_SUSPENDED,    // creation flags: resumed once trampoline->handle is set
    NULL                 // thread ID (optional, can be NULL)
  );

  assert(handle != NULL);

  trampoline->handle = handle;
  if (ResumeThread(handle) == (DWORD)-1)
    {
      fprintf(stderr, "*** ResumeThread failed with error %lu\n", GetLastError());
      exit(EXIT_FAILURE);
    }

  return handle;
}

/**
* Join with a running thread.
*/
int fzE_thread_join(void * thrd) {
  DWORD result = WaitForSingleObject((HANDLE)thrd, INFINITE);
  CloseHandle((HANDLE)thrd);
  switch (result)
    {
      case WAIT_OBJECT_0:
        return 0;
      case WAIT_ABANDONED:
        return 1;
      case WAIT_TIMEOUT:
        return 2;
      case WAIT_FAILED:
        {
          DWORD err = GetLastError();
          if (err == ERROR_INVALID_HANDLE)
            {
              return 3;
            }
          return 2;
        }
      default:
        assert(false);
        return -1;
    }
}


/*
 * Set the scheduling policy and priority of a running thread.
 */
int fzE_thread_setschedparam(void * thrd, int policy, int priority)
{
  return 38; // ENOSYS - Function not implemented
}


/*
 * Set the scheduling CPU affinity of a running thread.
 */
int fzE_thread_setaffinity(void * thrd, const void * cores, int length)
{
  return 38;
}


/*
 * Convert a FILETIME, which counts 100 nano second units, to nano seconds.
 */
static uint64_t fzE_filetime_to_ns(FILETIME ft)
{
  ULARGE_INTEGER u;
  u.LowPart  = ft.dwLowDateTime;
  u.HighPart = ft.dwHighDateTime;
  return u.QuadPart * 100;
}


/*
 * @return CPU time consumed by thread `thrd` in nano seconds, -1 on error.
 */
int64_t fzE_thread_cpu_time(void * thrd)
{
  FILETIME creation_time, exit_time, kernel_time, user_time;
  if (!GetThreadTimes((HANDLE)thrd, &creation_time, &exit_time, &kernel_time, &user_time))
    {
      return -1;
    }
  return (int64_t)(fzE_filetime_to_ns(kernel_time) + fzE_filetime_to_ns(user_time));
}


/**
 * Global lock
 */
void fzE_lock(void)
{
  EnterCriticalSection(&fzE_global_mutex);
}


/**
 * Global lock
 */
void fzE_unlock(void)
{
  LeaveCriticalSection(&fzE_global_mutex);
}


// combine NULL-terminated UTF-8 string array into wide string
wchar_t *build_unicode_args(char *args[], size_t argsLen) {

  // NYI: UNDER DEVELOPMENT: need to escape quotes (") ?

  size_t totalLen = 2;
  for (size_t i = 0; i < argsLen - 1; ++i) {
    totalLen += MultiByteToWideChar(CP_UTF8, 0, args[i], -1, NULL, 0) + 1 + sizeof(L"\"\" ");
  }
  wchar_t *cmd = (wchar_t *)malloc(totalLen * sizeof(wchar_t));
  assert(!!cmd);

  // wcscat requires the destination string to be null-terminated.
  cmd[0] = L'\0';

  for (size_t i = 0; i < argsLen - 1; ++i) {
    wchar_t *warg = utf8_to_wide_str(args[i]);
    if (!warg) {
      free(cmd);
      return NULL;
    }
    wcscat(cmd, L"\"");
    wcscat(cmd, warg);
    wcscat(cmd, L"\" ");
    free(warg);
  }

  return cmd;
}



wchar_t *build_unicode_environment_block(char *env[], size_t envLen) {
  size_t totalLen = 2; // Final null terminators
  for (size_t i = 0; i < envLen - 1; ++i) {
    totalLen += MultiByteToWideChar(CP_UTF8, 0, env[i], -1, NULL, 0)+1;
  }

  wchar_t *envBlock = (wchar_t *)malloc(totalLen * sizeof(wchar_t));
  assert(!!envBlock);

  wchar_t *ptr = envBlock;
  for (size_t i = 0; i < envLen - 1; ++i) {
    wchar_t *wenv = utf8_to_wide_str(env[i]);
    if (!wenv) {
      free(envBlock);
      return NULL;
    }
    size_t len = wcslen(wenv);
    wcscpy(ptr, wenv);
    ptr += len + 1;
    free(wenv);
  }
  // A Unicode environment block is terminated by four zero bytes:
  // two for the last string, two more to terminate the block.
  ptr[0] = 0;
  ptr[1] = 0;

  return envBlock;
}


static int fzE_process_create0(char *args[], size_t argsLen, char *env[], size_t envLen, int64_t *result) {

  // Programmatically controlling which handles are inherited by new processes in Win32
  // https://devblogs.microsoft.com/oldnewthing/20111216-00/?p=8873

  HANDLE hStdinRead, hStdinWrite;
  HANDLE hStdoutRead, hStdoutWrite;
  HANDLE hStderrRead, hStderrWrite;

  // we resolve app path manually, because we
  // want to pass empty env where PATH is not set
  // so app would not be found when passing
  // via args
  wchar_t *app = utf8_to_wide_str(args[0]);
  WCHAR resolvedPath[MAX_PATH];
  DWORD spw = SearchPathW(
    NULL,
    app,
    L".exe",
    MAX_PATH,
    resolvedPath,
    NULL
  );
  free(app);
  if (spw == 0) {
    SetLastError(ERROR_FILE_NOT_FOUND);
    return -1;
  }

  wchar_t *args_w = build_unicode_args(args, argsLen);
  wchar_t *envBlock = build_unicode_environment_block(env, envLen);

  if (!args_w || !envBlock) {
    free(args_w);
    free(envBlock);
    SetLastError(ERROR_INVALID_NAME);
    return -1;
  }

  SECURITY_ATTRIBUTES saAttr = {
      .nLength = sizeof(SECURITY_ATTRIBUTES),
      .bInheritHandle = TRUE,
      .lpSecurityDescriptor = NULL
  };

  BOOL ok = TRUE;
  if (!CreatePipe(&hStdinRead, &hStdinWrite, &saAttr, 0)) {
    ok = FALSE;
  } else if (!CreatePipe(&hStdoutRead, &hStdoutWrite, &saAttr, 0)) {
    CloseHandle(hStdinRead);
    CloseHandle(hStdinWrite);
    ok = FALSE;
  } else if (!CreatePipe(&hStderrRead, &hStderrWrite, &saAttr, 0)) {
    CloseHandle(hStdinRead);
    CloseHandle(hStdinWrite);
    CloseHandle(hStdoutRead);
    CloseHandle(hStdoutWrite);
    ok = FALSE;
  }
  if (!ok) {
    free(args_w);
    free(envBlock);
    return -1;
  }

  SetHandleInformation(hStdinWrite, HANDLE_FLAG_INHERIT, 0);
  SetHandleInformation(hStdoutRead, HANDLE_FLAG_INHERIT, 0);
  SetHandleInformation(hStderrRead, HANDLE_FLAG_INHERIT, 0);

  PROCESS_INFORMATION pi;
  STARTUPINFOW si = {0};
  si.cb = sizeof(STARTUPINFOW);
  si.dwFlags |= STARTF_USESTDHANDLES;
  si.hStdInput = hStdinRead;
  si.hStdOutput = hStdoutWrite;
  si.hStdError = hStderrWrite;

  BOOL success = CreateProcessW(
    resolvedPath,
    args_w,
    NULL,
    NULL,
    TRUE,
    CREATE_UNICODE_ENVIRONMENT,
    envBlock,
    NULL,
    &si,
    &pi
  );

  CloseHandle(hStdinRead);
  CloseHandle(hStdoutWrite);
  CloseHandle(hStderrWrite);

  free(args_w);
  free(envBlock);

  if (!success) {
    CloseHandle(hStdinWrite);
    CloseHandle(hStdoutRead);
    CloseHandle(hStderrRead);
    return -1;
  }

  CloseHandle(pi.hThread);

  result[0] = (int64_t)pi.hProcess;
  result[1] = (int64_t)hStdinWrite;
  result[2] = (int64_t)hStdoutRead;
  result[3] = (int64_t)hStderrRead;

  return 0;
}


int fzE_process_create(char *args[], size_t argsLen, char *env[], size_t envLen, int64_t *result) {
  // make sure no files are opened while we start child process
  fzE_lock();
  int res = fzE_process_create0(args, argsLen, env, envLen, result);
  fzE_unlock();
  return res;
}


// check the status of process p, does not wait for process to finish
//
// result
//   >=0 : the process exit code (including exception/termination codes)
//   -1  : process is still running
//   -2  : an error occurred when calling waitpid, check errno
int64_t fzE_process_poll(int64_t p){

  assert(p != 0);

  HANDLE h = (HANDLE)p;

  DWORD result = WaitForSingleObject(h, 0);

  if (result == WAIT_TIMEOUT)
    {
      return -1; // still running
    }

  if (result == WAIT_FAILED)
    {
      return -2;
    }

  DWORD status;

  if (!GetExitCodeProcess(h, &status))
    {
      return -2;
    }

  return (int64_t)status;
}

/**
 * close process handle, free memory
 */
int fzE_process_close(int64_t p)
{
  return CloseHandle((HANDLE)p)
    ? 0
    : 1;
}


// returns -1 on error or length of the hostname otherwise
//
int fzE_hostname(char *buf, size_t nbytes)
{
    if (buf == NULL || nbytes == 0)
        return -1;

    if (gethostname(buf, (int)nbytes) == SOCKET_ERROR) {
        return -1;
    }

    buf[nbytes - 1] = '\0';

    return (int)strnlen(buf, nbytes);
}


// open a new pipe
//
int fzE_pipe_create(int64_t *fds)
{
  HANDLE hRead, hWrite;

  SECURITY_ATTRIBUTES saAttr = {
    .nLength = sizeof(SECURITY_ATTRIBUTES),
    .bInheritHandle = FALSE,
    .lpSecurityDescriptor = NULL
  };

  if (CreatePipe(&hRead, &hWrite, &saAttr, 0)) {
    fds[0] = (int64_t) hRead;
    fds[1] = (int64_t) hWrite;
    return 0;
  }
  DWORD le = GetLastError();
  assert(le > 0);
  return (int)le;
}

// returns -1 on error, 0 on pipe exhausted/closed
// otherwise the number of bytes read
int fzE_pipe_read(int64_t desc, char * buf, size_t nbytes){
  DWORD bytesRead;
  if (!ReadFile((HANDLE)desc, buf, nbytes, &bytesRead, NULL)){
    return GetLastError() == ERROR_BROKEN_PIPE || GetLastError() == ERROR_OPERATION_ABORTED /* canceled by CancelIoEx in fzE_pipe_close */
      ? 0
      : -1;
  }
  return bytesRead;
}


// return -1 on error, the number of written bytes otherwise
int fzE_pipe_write(int64_t desc, char * buf, size_t nbytes){
  DWORD bytesWritten;
  if (!WriteFile((HANDLE)desc, buf, nbytes, &bytesWritten, NULL)){
    return -1;
  }
  return bytesWritten;
}


// return -1 on error, 0 on success
int fzE_pipe_close(int64_t desc){
  CancelIoEx((HANDLE)desc, NULL /* If this parameter is NULL, all I/O requests for the hFile parameter are canceled. */);
  return CloseHandle((HANDLE)desc)
    ? 0
    : -1;
}


// open_results[0] the error number
void * fzE_file_open(char * file_name, int64_t * open_results, file_open_mode mode)
{
  assert(mode >= 0 && mode <= 2);

  SECURITY_ATTRIBUTES sa = {0};
  sa.nLength = sizeof(SECURITY_ATTRIBUTES);
  sa.bInheritHandle = FALSE;
  sa.lpSecurityDescriptor = NULL;

  wchar_t* file_name_w = utf8_to_wide_str(file_name);

  HANDLE hFile = CreateFileW(
      file_name_w,
      GENERIC_READ | GENERIC_WRITE, // NYI: UNDER DEVELOPMENT: consider mode
      FILE_SHARE_READ,
      &sa,
      OPEN_ALWAYS,
      FILE_ATTRIBUTE_NORMAL | FILE_FLAG_SEQUENTIAL_SCAN,
      NULL
  );

  free(file_name_w);

  open_results[0] = hFile == INVALID_HANDLE_VALUE
    ? (int64_t)GetLastError()
    : 0;

  // align to posix api
  // mode=write, truncate file
  // mode=append, set file pointer to end of file
  if (hFile != INVALID_HANDLE_VALUE)
  {
    LARGE_INTEGER zero = {0}, new_pos = {0};
    if(mode == FZ_FILE_MODE_WRITE) {
      if (!SetFilePointerEx(hFile, zero, NULL, FILE_BEGIN)) {
        open_results[0] = (int64_t)GetLastError();
        CloseHandle(hFile);
        return NULL;
      }

      if (!SetEndOfFile(hFile)) {
        open_results[0] = (int64_t)GetLastError();
        CloseHandle(hFile);
        return NULL;
      }
    }
    else if (mode == FZ_FILE_MODE_APPEND && !SetFilePointerEx(hFile, zero, &new_pos, FILE_END)) {
      open_results[0] = (int64_t)GetLastError();
      CloseHandle(hFile);
      return NULL;
    }

  }

  return (void *)hFile;
}


void * fzE_mtx_init(void) {
  CRITICAL_SECTION *mtx = (CRITICAL_SECTION *)fzE_malloc_safe(sizeof(CRITICAL_SECTION));
  if (!InitializeCriticalSectionEx(mtx, 0, 0))
  {
    fzE_free(mtx);
    fprintf(stderr, "*** InitializeCriticalSectionEx failed\n");
    exit(EXIT_FAILURE);
  }
  return (void *)mtx;
}

int32_t fzE_mtx_lock(void *mtx) {
  EnterCriticalSection((CRITICAL_SECTION *)mtx);
  return 0;
}

int32_t fzE_mtx_trylock(void *mtx) {
  return TryEnterCriticalSection((CRITICAL_SECTION *)mtx) ? 0 : -1;
}

int32_t fzE_mtx_unlock(void *mtx) {
  LeaveCriticalSection((CRITICAL_SECTION *)mtx);
  return 0;
}

void fzE_mtx_destroy(void *mtx) {
  DeleteCriticalSection((CRITICAL_SECTION *)mtx);
  fzE_free(mtx);
}

/**
 * initialize a condition
 *
 * @param clock the clock to be used:
 *
 *   - 0 for CLOCK_REALTIME (which is not a real-time clock, but wallclock time)
 *   - 1 for CLOCK_MONOTONIC (which does not jump for leap seconds or when system time is changed)
 *
 * NYI: support for other values defined in
 * /usr/include/x86_64-linux-gnu/bits/time.h for CPU-time, coarse time etc.
 *
 * @return NULL on error or pointer to condition
 *         NOTE: eventually needs to be destroyed via fzE_cnd_destroy.
 */
void * fzE_cnd_init(int clock) {
  // NYI: UNDER DEVELOPMENT: clock is ignored for condition variable
  CONDITION_VARIABLE *cnd = (CONDITION_VARIABLE *)fzE_malloc_safe(sizeof(CONDITION_VARIABLE));
  InitializeConditionVariable(cnd);
  return (void *)cnd;
}

void fzE_cnd_signal(void *cnd) {
  WakeConditionVariable((CONDITION_VARIABLE *)cnd);
}

void fzE_cnd_broadcast(void *cnd) {
  WakeAllConditionVariable((CONDITION_VARIABLE *)cnd);
}

void fzE_cnd_wait(void *cnd, void *mtx) {
  BOOL ok = SleepConditionVariableCS(
      (CONDITION_VARIABLE *)cnd,
      (CRITICAL_SECTION *)mtx,
      INFINITE);
  if (!ok)
    {
      fprintf(stderr, "*** SleepConditionVariableCS failed\n");
      exit(EXIT_FAILURE);
    }
}

void fzE_cnd_timedwait(void *cnd, void *mtx, uint64_t time_ns) {
  DWORD ms = (DWORD)(time_ns / 1000000);
  BOOL ok = SleepConditionVariableCS(
      (CONDITION_VARIABLE *)cnd,
      (CRITICAL_SECTION *)mtx,
      ms);
  if (!ok && GetLastError() != ERROR_TIMEOUT)
    {
      fprintf(stderr, "*** SleepConditionVariableCS failed\n");
      exit(EXIT_FAILURE);
    }
}

void fzE_cnd_destroy(void *cnd) {
  // Windows CONDITION_VARIABLEs do not need explicit destruction.
  fzE_free(cnd);
}


int32_t fzE_file_read(void * file, void * buf, int32_t size)
{
  DWORD bytesRead = 0;
  BOOL success = ReadFile(file, buf, (DWORD)size, &bytesRead, NULL);

  return success
    ? (int32_t)bytesRead
    : (GetLastError() == ERROR_BROKEN_PIPE ? 0 : -1);
}


/**
 * result is a 32-bit array
 *
 * result[0] = year
 * result[1] = month
 * result[2] = day_in_month
 * result[3] = hour
 * result[4] = min
 * result[5] = sec
 * result[6] = nanosec;
 */
void fzE_date_time(int32_t * result)
{
  time_t rawtime;
  LARGE_INTEGER counter;
  time(&rawtime);
  QueryPerformanceCounter(&counter);
  struct tm * ptm = gmtime(&rawtime);
  ((int32_t *)result)[0] = ptm->tm_year+1900;
  ((int32_t *)result)[1] = ptm->tm_mon+1;
  ((int32_t *)result)[2] = ptm->tm_mday;
  ((int32_t *)result)[3] = ptm->tm_hour;
  ((int32_t *)result)[4] = ptm->tm_min;
  ((int32_t *)result)[5] = ptm->tm_sec;
  long long billion = 1000000000;
  // NYI: UNDER DEVELOPMENT: check if there is a better way
  ((int32_t *)result)[6] = (int32_t)(counter.QuadPart % billion);
}


int32_t fzE_file_write(void * file, void * buf, int32_t size)
{
  DWORD written = 0;
  BOOL result = WriteFile((HANDLE)file, buf, (DWORD)size, &written, NULL);
  return result
    ? (int32_t)written
    : -1;
}

int32_t fzE_file_move(const char *oldpath, const char *newpath)
{
  wchar_t* oldpath_w = utf8_to_wide_str(oldpath);
  wchar_t* newpath_w = utf8_to_wide_str(newpath);
  int32_t result = MoveFileW(oldpath_w, newpath_w) ? 0 : -1;
  free(newpath_w);
  free(oldpath_w);
  return result;
}



int32_t fzE_file_close(void *file)
{
  return CloseHandle((HANDLE)file)
    ? 0
    : -1;
}

int32_t fzE_file_seek(void *file, int64_t offset)
{
  LARGE_INTEGER li;
  li.QuadPart = offset;
  return SetFilePointerEx((HANDLE)file, li, NULL, FILE_BEGIN)
    ? 0
    : -1;
}

int64_t fzE_file_position(void *file)
{
  LARGE_INTEGER pos;
  LARGE_INTEGER zero = {0};
  return (SetFilePointerEx((HANDLE)file, zero, &pos, FILE_CURRENT))
    ? pos.QuadPart
    : -1;
}

int32_t fzE_file_flush(void *file)
{
  HANDLE h = (HANDLE)file;

  // flushing stdout/stderr does not work
  if (GetFileType(h) == FILE_TYPE_CHAR)
  {
    return 0;
  }
  return FlushFileBuffers(h)
    ? 0
    : -1;
}

void * fzE_file_stdin (void) { return GetStdHandle(STD_INPUT_HANDLE); }
void * fzE_file_stdout(void) { return GetStdHandle(STD_OUTPUT_HANDLE); }
void * fzE_file_stderr(void) { return GetStdHandle(STD_ERROR_HANDLE); }

int fzE_send_signal(int64_t pid, int sig)
{
  if (sig == 9 /* KILL */ || sig == 15 /* TERM */)
    {
      return TerminateProcess((HANDLE)pid, 1) ? 0 : -1;
    }
  // windows does not have signals
  return -1;
}

int32_t fzE_path_max(void)
{
  return MAX_PATH;
}

int64_t fzE_page_size(void)
{
  SYSTEM_INFO sys_info;
  GetSystemInfo(&sys_info);
  return (int64_t)(uint64_t)sys_info.dwPageSize;
}

int64_t fzE_mmap_offset_multiple(void)
{
  SYSTEM_INFO sys_info;
  GetSystemInfo(&sys_info);
  return (int64_t)(uint64_t)sys_info.dwAllocationGranularity;
}

// convert C:\path\file to /c/path/file
//
int as_posix_style_path(void * buf, size_t size)
{
  // turn C: into /C
  ((char * )buf)[1] = ((char * )buf)[0];
  ((char * )buf)[0] = '/';
  for (char *p = buf; *p; ++p) {
    if (*p == '\\') {
      *p = '/';
    }
  }
  return 0;
}

int fzE_cwd(void * buf, size_t size)
{
  return _getcwd(buf, size) == NULL
    ? -1
    : as_posix_style_path(buf, size);
}

int fzE_isnan(double d)
{
  return isnan(d);
}


/**
 * wrapper around DTRACE_PROBE
 */
void fzE_dtrace_probe(char col, const char* msg)
{
  // NYI: UNDER DEVELOPMENT: No support for DTRACE_PROBE for windows yet
}
